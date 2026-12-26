package Utils;

import Model.CardInstance;
import Model.CardSpecs.Keywords;
import Model.PlayerInstance;
import Model.UnitInstance;

import java.util.ArrayList;
import java.util.List;

import static Model.CardSpecs.Zone.BOARD;

public final class CombatResolver {
    // Flip these if you want MTG-style untapped-only Guard or capped Lifelink.
    private static final boolean TAPPED_GUARD_BLOCKS = true;
    private static final boolean CAP_LIFELINK_AT_MAX_HP = false;
    private static final int PLAYER_MAX_HP = 30;

    public record CombatResult(
            boolean executed,
            int damageToDefenderUnit,
            int damageToDefendingPlayer,
            int damageToAttacker,
            int attackerLifelinkHealed,
            int defenderLifelinkHealed,
            boolean attackerDied,
            boolean defenderUnitDied,
            boolean defendingPlayerDefeated
    ) {
        private static final CombatResult FAILED =
                new CombatResult(false, 0, 0, 0, 0, 0, false, false, false);
    }

    private CombatResolver() {}

    // --- Target legality -----------------------------------------------------

    public static boolean canAttack(UnitInstance attacker) {
        return attacker != null
                && attacker.getZone() == BOARD
                && !attacker.isTapped
                && !attacker.isDead()
                && attacker.power > 0
                && attacker.getOwner() != null
                && (!attacker.hasEnteredThisTurn() || attacker.hasKeyword(Keywords.HASTE));
    }

    public static boolean canAttack(UnitInstance attacker, UnitInstance target) {
        if (!canAttack(attacker) || target == null || !canEngage(attacker, target)) {
            return false;
        }
        PlayerInstance defender = target.getOwner();
        if (defender == null || defender == attacker.getOwner() || defender.hp <= 0) {
            return false;
        }
        if (attacker.hasKeyword(Keywords.SABOTEUR)) {
            return true;
        }
        return !hasBlockingGuard(attacker, defender) || blocksAsGuard(attacker, target);
    }

    public static boolean canAttack(UnitInstance attacker, PlayerInstance defender) {
        if (!canAttack(attacker) || defender == null || defender == attacker.getOwner() || defender.hp <= 0) {
            return false;
        }
        return !hasBlockingGuard(attacker, defender);
    }

    public static List<UnitInstance> getLegalUnitTargets(UnitInstance attacker, PlayerInstance defender) {
        if (!canAttack(attacker)
                || defender == null
                || defender == attacker.getOwner()
                || defender.hp <= 0
                || defender.board == null) {
            return List.of();
        }

        List<UnitInstance> engageable = new ArrayList<>();
        List<UnitInstance> blockingGuards = new ArrayList<>();

        for (CardInstance card : defender.board) {
            if (card instanceof UnitInstance unit && canEngage(attacker, unit)) {
                engageable.add(unit);
                if (blocksAsGuard(attacker, unit)) {
                    blockingGuards.add(unit);
                }
            }
        }

        if (!attacker.hasKeyword(Keywords.SABOTEUR) && !blockingGuards.isEmpty()) {
            return List.copyOf(blockingGuards);
        }
        return List.copyOf(engageable);
    }

    public static List<UnitInstance> getLegalAttackers(PlayerInstance player) {
        if (player == null || player.board == null) {
            return List.of();
        }
        List<UnitInstance> attackers = new ArrayList<>();
        for (CardInstance card : player.board) {
            if (card instanceof UnitInstance unit && canAttack(unit)) {
                attackers.add(unit);
            }
        }
        return List.copyOf(attackers);
    }

    private static boolean canEngage(UnitInstance attacker, UnitInstance defender) {
        if (defender == null || defender.getZone() != BOARD || defender.isDead()) {
            return false;
        }
        if (defender.hasKeyword(Keywords.FLYING)) {
            return attacker.hasKeyword(Keywords.FLYING) || attacker.hasKeyword(Keywords.REACH);
        }
        return true;
    }

    private static boolean blocksAsGuard(UnitInstance attacker, UnitInstance defender) {
        if (!defender.isGuard() || !canEngage(attacker, defender)) {
            return false;
        }
        if (!TAPPED_GUARD_BLOCKS && defender.isTapped) {
            return false;
        }
        // Flyers bypass ground GUARD units unless that GUARD also has FLYING or REACH.
        if (attacker.hasKeyword(Keywords.FLYING)) {
            return defender.hasKeyword(Keywords.FLYING) || defender.hasKeyword(Keywords.REACH);
        }
        return true;
    }

    private static boolean hasBlockingGuard(UnitInstance attacker, PlayerInstance defender) {
        if (attacker.hasKeyword(Keywords.SABOTEUR) || defender == null || defender.board == null) {
            return false;
        }
        for (CardInstance card : defender.board) {
            if (card instanceof UnitInstance unit && blocksAsGuard(attacker, unit)) {
                return true;
            }
        }
        return false;
    }

    // --- Two-step combat resolution ------------------------------------------

    public static CombatResult resolveAttack(UnitInstance attacker, UnitInstance defenderUnit) {
        if (!canAttack(attacker, defenderUnit)) {
            return CombatResult.FAILED;
        }
        return executeCombat(attacker, defenderUnit, defenderUnit.getOwner());
    }

    public static CombatResult resolveAttack(UnitInstance attacker, PlayerInstance defendingPlayer) {
        if (!canAttack(attacker, defendingPlayer)) {
            return CombatResult.FAILED;
        }
        return executeCombat(attacker, null, defendingPlayer);
    }

    /**
     * Reusable for non-combat damage in AbilityUtils.DEAL_DAMAGE.
     * Returns actual HP gained by the source unit's owner.
     */
    public static int applyLifelink(UnitInstance source, int damageDealt) {
        if (source == null || damageDealt <= 0 || !source.hasKeyword(Keywords.LIFELINK)) {
            return 0;
        }
        PlayerInstance owner = source.getOwner();
        if (owner == null) {
            return 0;
        }
        if (CAP_LIFELINK_AT_MAX_HP) {
            if (owner.hp >= PLAYER_MAX_HP) {
                return 0;
            }
            int before = owner.hp;
            owner.hp = Math.min(owner.hp + damageDealt, PLAYER_MAX_HP);
            return owner.hp - before;
        }
        owner.hp += damageDealt;
        return damageDealt;
    }

    private static final class DamageTotals {
        int toDefenderUnit;
        int toDefendingPlayer;
        int toAttacker;
        int attackerLifelink;
        int defenderLifelink;
    }

    private static CombatResult executeCombat(
            UnitInstance attacker,
            UnitInstance defenderUnit,
            PlayerInstance defendingPlayer
    ) {
        attacker.tap();

        DamageTotals totals = new DamageTotals();

        boolean runFirstStrikeStep = dealsFirstStrikeDamage(attacker)
                || (defenderUnit != null && dealsFirstStrikeDamage(defenderUnit));

        if (runFirstStrikeStep) {
            applyDamageStep(attacker, defenderUnit, defendingPlayer, true, totals);
        }

        if (defendingPlayer.hp > 0) {
            applyDamageStep(attacker, defenderUnit, defendingPlayer, false, totals);
        }

        return new CombatResult(
                true,
                totals.toDefenderUnit,
                totals.toDefendingPlayer,
                totals.toAttacker,
                totals.attackerLifelink,
                totals.defenderLifelink,
                attacker.isDead(),
                defenderUnit != null && defenderUnit.isDead(),
                defendingPlayer.hp <= 0
        );
    }

    private static void applyDamageStep(
            UnitInstance attacker,
            UnitInstance defenderUnit,
            PlayerInstance defendingPlayer,
            boolean firstStrikeStep,
            DamageTotals totals
    ) {
        // Compute participation before either side applies damage so combat inside a step is simultaneous.
        boolean attackerActs = !attacker.isDead()
                && attacker.power > 0
                && (firstStrikeStep ? dealsFirstStrikeDamage(attacker) : dealsRegularDamage(attacker));

        boolean defenderActs = defenderUnit != null
                && !defenderUnit.isDead()
                && defenderUnit.power > 0
                && (firstStrikeStep ? dealsFirstStrikeDamage(defenderUnit) : dealsRegularDamage(defenderUnit));

        if (attackerActs) {
            if (defenderUnit == null) {
                if (defendingPlayer.hp > 0) {
                    defendingPlayer.hp -= attacker.power;
                    totals.toDefendingPlayer += attacker.power;
                    totals.attackerLifelink += applyLifelink(attacker, attacker.power);
                }
            } else if (!defenderUnit.isDead() || attacker.hasKeyword(Keywords.TRAMPLE)) {
                boolean hasDeathtouch = attacker.hasKeyword(Keywords.DEATHTOUCH);
                int damageToUnit = attacker.power;
                int trampleDamage = 0;

                if (attacker.hasKeyword(Keywords.TRAMPLE)) {
                    int lethalNeeded = defenderUnit.isDead()
                            ? 0
                            : (hasDeathtouch ? Math.min(1, defenderUnit.health) : Math.max(0, defenderUnit.health));
                    damageToUnit = Math.min(attacker.power, lethalNeeded);
                    trampleDamage = attacker.power - damageToUnit;
                }

                if (damageToUnit > 0) {
                    defenderUnit.takeDamage(damageToUnit, hasDeathtouch);
                    totals.toDefenderUnit += damageToUnit;
                }
                if (trampleDamage > 0) {
                    defendingPlayer.hp -= trampleDamage;
                    totals.toDefendingPlayer += trampleDamage;
                }
                totals.attackerLifelink += applyLifelink(attacker, damageToUnit + trampleDamage);
            }
        }

        if (defenderActs) {
            boolean hasDeathtouch = defenderUnit.hasKeyword(Keywords.DEATHTOUCH);
            attacker.takeDamage(defenderUnit.power, hasDeathtouch);
            totals.toAttacker += defenderUnit.power;
            totals.defenderLifelink += applyLifelink(defenderUnit, defenderUnit.power);
        }
    }

    private static boolean dealsFirstStrikeDamage(UnitInstance unit) {
        return unit.hasKeyword(Keywords.FIRST_STRIKE) || unit.hasKeyword(Keywords.DOUBLE_STRIKE);
    }

    private static boolean dealsRegularDamage(UnitInstance unit) {
        return !unit.hasKeyword(Keywords.FIRST_STRIKE) || unit.hasKeyword(Keywords.DOUBLE_STRIKE);
    }
}