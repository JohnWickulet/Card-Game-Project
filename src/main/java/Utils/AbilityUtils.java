package Utils;

import MatchManagement.MatchManager;
import Model.*;
import Model.CardSpecs.*;

import java.util.ArrayList;
import java.util.List;

import static Model.CardSpecs.Zone.DISCARD;
import static Model.CardSpecs.Zone.HAND;

public class AbilityUtils {

    /**
     *  Target can be: a player(including self), all players, a card(including self), other cards
     *  For the optional tag inside an effect: this will be checked by the MatchManager; if the returned list is null, either no target is available or the player chose not to target
     */
    public static void effectResolution(EffectSpec effect, CardInstance origin, MatchManager match, List<Object> previousTargets) {
        if (effect == null)
            return;

        boolean isSuccessful = false;
        List<Object> targets = match.requestTargets(effect, origin, previousTargets);
        List<Object> nextPrevious = (targets == null || targets.isEmpty())
                ? List.of()
                : List.copyOf(targets);
        List<PermanentInstance> toDiscard = new ArrayList<>();

        if (targets != null && !targets.isEmpty()) {
            isSuccessful = true;
            switch (effect.api()) {
                case "DEAL_DAMAGE":
                    UnitInstance sourceUnit = origin instanceof UnitInstance u ? u : null;
                    boolean isDeathtouch = sourceUnit != null && sourceUnit.hasKeyword(Keywords.DEATHTOUCH);
                    List<UnitInstance> lethalUnits = new ArrayList<>();
                    for (Object target : targets) {
                        if (target instanceof PlayerInstance player) {
                            if (effect.amount() > 0) {
                                player.hp -= effect.amount();
                                CombatResolver.applyLifelink(sourceUnit, effect.amount());
                            }
                        } else if (target instanceof UnitInstance unit) {
                            int dealt = unit.takeDamage(effect.amount(), isDeathtouch);
                            CombatResolver.applyLifelink(sourceUnit, dealt);
                            if (unit.isDead()) {
                                lethalUnits.add(unit);
                            }
                        }
                    }
                    if (!lethalUnits.isEmpty()) {
                        match.movePermanentsToDiscard(lethalUnits);
                    }
                    break;

                case "HEAL":
                    for (Object target : targets) {
                        if (target instanceof PlayerInstance player) {
                            if (effect.amount() > 0 && player.hp < 40) {
                                player.hp = Math.min(player.hp + effect.amount(), 40);
                            }
                        } else if (target instanceof UnitInstance unit
                                && unit.getZone() == Zone.BOARD
                                && !unit.isDead()) {
                            unit.heal(effect.amount());
                        }
                    }
                    break;

                case "SACRIFICE": // can only be done on other cards; since list is not empty the player chose to discard
                    for (Object target : targets) {
                        if (target instanceof PermanentInstance perm) {
                            toDiscard.add(perm);
                        }
                    }
                    if (!toDiscard.isEmpty()) {
                        match.movePermanentsToDiscard(toDiscard);
                    }
                    break;

                case "CREATE":
                    isSuccessful = false;
                    int count = effect.amount();
                    if (count < 0) {
                        throw new IllegalArgumentException("CREATE amount cannot be negative: " + count);
                    }
                    if (effect.tokenId() == null || effect.tokenId().isBlank()) {
                        throw new IllegalArgumentException("CREATE effect requires a non-blank tokenId");
                    }
                    if (count == 0) {
                        break;
                    }
                    List<CardInstance> created = new ArrayList<>();
                    for (Object target : targets) {
                        if (target instanceof PlayerInstance player) {
                            for (int i = 0; i < count; i++) {
                                created.add(match.spawnToken(effect.tokenId(), player));
                            }
                        } else {
                            throw new IllegalArgumentException(
                                    "CREATE target must be a PlayerInstance, got: "
                                            + target.getClass().getSimpleName());
                        }
                    }
                    if (!created.isEmpty()) {
                        isSuccessful = true;
                        nextPrevious = List.copyOf(created);
                    }
                    break;

                case "MILL": // can only be done on other players
                    for (Object target : targets)
                        match.millCards((PlayerInstance) target, effect.amount());
                    break;

                case "BUFF":
                    for (Object target : targets) {
                        UnitInstance unit = (UnitInstance) target;
                        if ("HEALTH".equals(effect.stat())) {
                            match.addModifier(effect.duration(), new Modifier(effect.amount(), 0, unit));
                        } else if ("POWER".equals(effect.stat())) {
                            match.addModifier(effect.duration(), new Modifier(0, effect.amount(), unit));
                        } else if (Keywords.isValid(effect.stat())) {
                            match.addModifier(effect.duration(), new Modifier(effect.stat(), unit));
                        } else {
                            throw new IllegalArgumentException("Unknown BUFF stat/keyword: " + effect.stat());
                        }
                    }
                    break;

                case "DEBUFF": // creates a modifier class handled by the match; can only be applied to units
                    for (Object target : targets)
                        match.addModifier(effect.duration(), new Modifier(("HEALTH".equals(effect.stat())) ? -effect.amount() : 0, ("POWER".equals(effect.stat())) ? -effect.amount() : 0, (UnitInstance) target));
                    break;

                case "TAP": // can only be applied to permanents
                    for (Object target : targets)
                        ((PermanentInstance) target).tap();
                    break;

                case "UNTAP":  // can only be applied to permanents
                    for (Object target : targets)
                        ((PermanentInstance) target).untap();
                    break;

                case "DESTROY": // can only be applied to permanents
                    for (Object target : targets) {
                        if (target instanceof PermanentInstance perm) {
                            toDiscard.add(perm);
                        }
                    }
                    if (!toDiscard.isEmpty()) {
                        match.movePermanentsToDiscard(toDiscard);
                    }
                    break;

                case "DISCARD":
                    isSuccessful = false;
                    for (Object target : targets) {
                        if (target instanceof PlayerInstance player) {
                            List<CardDefinition> chosen = match.chooseCardsFromHand(player, effect, origin);
                            if (chosen != null)
                                for (CardDefinition card : chosen)
                                    if (match.discardFromHand(player, card))
                                        isSuccessful = true;
                        }
                    }
                    break;

                case "EXILE":
                    Object first = targets.getFirst();
                    if (first instanceof PermanentInstance) {
                        List<PermanentInstance> toExile = new ArrayList<>();
                        for (Object target : targets) {
                            if (target instanceof PermanentInstance perm) {
                                toExile.add(perm);
                            }
                        }
                        isSuccessful = !toExile.isEmpty() && match.movePermanentsToExile(toExile);
                    } else if (first instanceof PlayerInstance) {
                        isSuccessful = false;
                        String filter = effect.validTarget();
                        if (filter == null) {
                            throw new IllegalArgumentException("EXILE on player requires a validTarget starting with HAND or DISCARD");
                        }
                        if (filter.startsWith("HAND")) {
                            for (Object target : targets) {
                                PlayerInstance player = (PlayerInstance) target;
                                List<CardDefinition> chosen = match.chooseCardsFromHand(player, effect, origin);
                                if (chosen != null) {
                                    for (CardDefinition card : chosen) {
                                        if (match.exileFromZone(player, card, HAND)) {
                                            isSuccessful = true;
                                        }
                                    }
                                }
                            }
                        } else if (filter.startsWith("DISCARD")) {
                            for (Object target : targets) {
                                PlayerInstance player = (PlayerInstance) target;
                                List<CardDefinition> chosen = match.chooseCardsFromDiscard(player, effect, origin);
                                if (chosen != null) {
                                    for (CardDefinition card : chosen) {
                                        if (match.exileFromZone(player, card, DISCARD)) {
                                            isSuccessful = true;
                                        }
                                    }
                                }
                            }
                        } else {
                            throw new UnsupportedOperationException("Unsupported EXILE zone filter: " + filter);
                        }
                    } else {
                        throw new IllegalArgumentException("Unsupported EXILE target type: " + first.getClass().getSimpleName());
                    }
                    break;


                default:
                    throw new UnsupportedOperationException("Invalid Op: " + effect.api());
            }
        }

        if (isSuccessful && effect.onSuccess() != null)
            effectResolution(effect.onSuccess(), origin, match, nextPrevious);

        if (effect.subAbility() != null)
            effectResolution(effect.subAbility(), origin, match, nextPrevious);
    }

    public static void effectResolution(EffectSpec effect, CardInstance origin, MatchManager match) {
        effectResolution(effect, origin, match, List.of());
    }
}