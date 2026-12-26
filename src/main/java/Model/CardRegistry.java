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
        }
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
