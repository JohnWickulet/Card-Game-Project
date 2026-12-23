package Utils;

import MatchManagement.MatchManager;
import Model.CardInstance;
import Model.CardSpecs.*;
import Model.PlayerInstance;
import Model.UnitInstance;

import java.util.List;

public class AbilityUtils {

    /**
     *  Target can be: a player(including self), all players, a card(including self), other cards
     *  For the optional tag inside an effect: this will be checked by the MatchManager; if the returned list is null, either no target is available or the player chose not to target
    */
    public static void effectResolution(EffectSpec effect, CardInstance origin, MatchManager match) {
        if (effect == null)
            return;

        boolean isSuccessful = false;
        List<Object> targets = match.requestTargets(effect, origin);

        if (targets != null && !targets.isEmpty()) {
            isSuccessful = true;
            switch (effect.api()) {
                case "DEAL_DAMAGE":
                    for (Object target : targets)
                        if (target instanceof PlayerInstance)
                            ((PlayerInstance) target).hp -= effect.amount();
                        else if (target instanceof UnitInstance)
                            ((UnitInstance) target).health -= effect.amount();
                    break;

                case "HEAL":
                    for (Object target : targets)
                        if (target instanceof PlayerInstance)
                            ((PlayerInstance) target).hp = Math.min(effect.amount() + ((PlayerInstance) target).hp, 30);
                        else if (target instanceof UnitInstance)
                            ((UnitInstance) target).health = Math.min(effect.amount() + ((UnitInstance) target).health, ((UnitInstance) target).getMaxHp());
                    break;

                case "SACRIFICE": // can only be done on other cards; since list is not empty the player chose to discard
                    for (Object target : targets)
                            ((CardInstance) target).discardCard();
                    break;

                case "MILL": // can only be done on other players
                    for (Object target : targets)
                        ((PlayerInstance) target).millCards(effect.amount());
                    break;

                case "BUFF": // creates a buff class handled by the match
            }
        }

        if (isSuccessful && effect.onSuccess() != null)
            effectResolution(effect.onSuccess(), origin, match);

        if (effect.subAbility() != null)
            effectResolution(effect.subAbility(), origin, match);
    }
}
