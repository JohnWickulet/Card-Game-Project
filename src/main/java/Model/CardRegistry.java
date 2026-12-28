package Model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

public class CardRegistry {
    private final Map<String,CardDefinition> cards = new HashMap<>();
    private final ObjectMapper mapper = new ObjectMapper()
            .setVisibility(PropertyAccessor.FIELD, JsonAutoDetect.Visibility.ANY);

    public void loadFromDirectory(Path cardsDir) throws IOException{
        cards.clear();
        try(Stream<Path> paths = Files.list(cardsDir)){
            List<Path> jsonFiles = paths.filter(p -> p.toString().endsWith(".json")).sorted().toList();
            for (Path file : jsonFiles){
                CardDefinition def = mapper.readValue(file.toFile(),CardDefinition.class);
                if(def.getId() == null || def.getId().isBlank()){
                    throw new IllegalStateException("Missing card id in " + file.getFileName());
                }
                if(cards.putIfAbsent(def.getId(),def) != null){
                    throw new IllegalStateException("Duplicate card id: " + def.getId());
                }
            }
        }
        validateReferences();
    }

    private void validateReferences() {
        for (CardDefinition def : cards.values()) {
            if (def instanceof UnitDefinition unit) {
                for (String keyword : unit.getKeywords()) {
                    if (!CardSpecs.Keywords.isValid(keyword)) {
                        throw new IllegalStateException(
                                "Unit " + unit.getId() + " has unknown keyword: '" + keyword + "'");
                    }
                }
                for (CardSpecs.AuraSpec aura : unit.getAuras()) {
                    if (aura != null && aura.grantedKeywords() != null) {
                        for (String kw : aura.grantedKeywords()) {
                            if (!CardSpecs.Keywords.isValid(kw)) {
                                throw new IllegalStateException(
                                        "Unit " + unit.getId() + " aura has unknown keyword: '" + kw + "'");
                            }
                        }
                    }
                }
            }
            if (def instanceof ArtifactDefinition artifact) {
                for (CardSpecs.AuraSpec aura : artifact.getAuras()) {
                    if (aura != null && aura.grantedKeywords() != null) {
                        for (String kw : aura.grantedKeywords()) {
                            if (!CardSpecs.Keywords.isValid(kw)) {
                                throw new IllegalStateException(
                                        "Artifact " + artifact.getId() + " aura has unknown keyword: '" + kw + "'");
                            }
                        }
                    }
                }
            }
            if (def instanceof ChampionDefinition champion && champion.getLevelUp() != null) {
                CardSpecs.LevelUpSpec levelUp = champion.getLevelUp();
                if (levelUp.threshold() <= 0) {
                    throw new IllegalStateException(
                            "Champion " + champion.getId() + " must have a positive levelUp threshold: " + levelUp.threshold());
                }
                if (levelUp.mode() == null || levelUp.mode().isBlank()) {
                    throw new IllegalStateException(
                            "Champion " + champion.getId() + " has missing levelUp mode");
                }
                if ("PHASE".equals(levelUp.mode()) && (levelUp.phase() == null || levelUp.phase().isBlank())) {
                    throw new IllegalStateException(
                            "Champion " + champion.getId() + " has PHASE levelUp mode with missing phase");
                }
                String leveledId = levelUp.leveledFormId();
                if (leveledId == null || !cards.containsKey(leveledId)) {
                    throw new IllegalStateException(
                            "Champion " + champion.getId() + " references missing leveled up id: " + leveledId);
                }
                if (!(cards.get(leveledId) instanceof ChampionDefinition)) {
                    throw new IllegalStateException(
                            "Champion " + champion.getId() + " leveledFormId '" + leveledId + "' is not a ChampionDefinition");
                }
            }
            if (def instanceof UpgradeDefinition upgrade) {
                for (String keyword : upgrade.getGrantedKeywords()) {
                    if (!CardSpecs.Keywords.isValid(keyword)) {
                        throw new IllegalStateException(
                                "Upgrade " + upgrade.getId() + " has unknown keyword: '" + keyword + "'");
                    }
                }
            }
            validateCardEffects(def);
        }
    }

    private void validateCardEffects(CardDefinition def) {
        if (def instanceof UnitDefinition unit) {
            if (unit.getTriggers() != null) {
                for (CardSpecs.TriggerSpec trigger : unit.getTriggers()) {
                    if (trigger != null) {
                        validateEffectTree(def.getId(), trigger.execute());
                    }
                }
            }
            if (unit.getActivatedAbilities() != null) {
                for (CardSpecs.ActivatedAbilitySpec ability : unit.getActivatedAbilities()) {
                    if (ability != null) {
                        validateEffectTree(def.getId(), ability.execute());
                    }
                }
            }
        } else if (def instanceof ArtifactDefinition artifact) {
            if (artifact.getTriggers() != null) {
                for (CardSpecs.TriggerSpec trigger : artifact.getTriggers()) {
                    if (trigger != null) {
                        validateEffectTree(def.getId(), trigger.execute());
                    }
                }
            }
            if (artifact.getActivatedAbility() != null) {
                for (CardSpecs.ActivatedAbilitySpec ability : artifact.getActivatedAbility()) {
                    if (ability != null) {
                        validateEffectTree(def.getId(), ability.execute());
                    }
                }
            }
        } else if (def instanceof UpgradeDefinition upgrade) {
            if (upgrade.getGrantedTriggers() != null) {
                for (CardSpecs.TriggerSpec trigger : upgrade.getGrantedTriggers()) {
                    if (trigger != null) {
                        validateEffectTree(def.getId(), trigger.execute());
                    }
                }
            }
        } else if (def instanceof EventDefinition event) {
            // EventDefinition.java is not attached; rename getEffects() if needed.
            if (event.getEffects() != null) {
                for (CardSpecs.EffectSpec effect : event.getEffects()) {
                    validateEffectTree(def.getId(), effect);
                }
            }
        }
    }

    private void validateEffectTree(String cardId, CardSpecs.EffectSpec effect) {
        if (effect == null) {
            return;
        }
        if ("CREATE".equals(effect.api())) {
            String tokenId = effect.tokenId();
            if (tokenId == null || tokenId.isBlank()) {
                throw new IllegalStateException(
                        "Card '" + cardId + "' has CREATE effect with missing tokenId");
            }
            CardDefinition tokenDef = cards.get(tokenId);
            if (tokenDef == null) {
                throw new IllegalStateException(
                        "Card '" + cardId + "' references missing tokenId: '" + tokenId + "'");
            }
            if (!(tokenDef instanceof UnitDefinition || tokenDef instanceof ArtifactDefinition)) {
                throw new IllegalStateException(
                        "Card '" + cardId + "' CREATE tokenId '" + tokenId
                                + "' must be a UNIT, CHAMPION, or ARTIFACT (got " + tokenDef.getCardType() + ")");
            }
            if (effect.amount() <= 0) {
                throw new IllegalStateException(
                        "Card '" + cardId + "' CREATE effect must have positive amount: " + effect.amount());
            }
        }
        validateEffectTree(cardId, effect.onSuccess());
        validateEffectTree(cardId, effect.subAbility());
    }

    public CardDefinition get(String cardId){
        CardDefinition def = cards.get(cardId);
        if(def == null){
            throw new NoSuchElementException("Unknown card Id: " + cardId);
        }
        return def;
    }

    public Collection<CardDefinition> getAll(){
        return Collections.unmodifiableCollection(cards.values());
    }

    public List<CardDefinition> getCollectible(){
        return cards.values().stream().filter(CardDefinition::isCollectible).toList();
    }
}
