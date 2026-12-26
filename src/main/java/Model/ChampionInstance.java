package Model;

import Model.CardSpecs.LevelUpSpec;

import static Model.CardSpecs.Zone.BOARD;

public class ChampionInstance extends UnitInstance {
    private boolean leveled = false;
    private int levelUpProgress = 0; // Used when levelUp.boardOnly() is true

    public ChampionInstance(ChampionDefinition definition, PlayerInstance owner) {
        super(definition, owner);
    }

    @Override
    public ChampionDefinition getDefinition() {
        return (ChampionDefinition) definition;
    }

    public LevelUpSpec getLevelUpSpec() {
        ChampionDefinition def = getDefinition();
        return def != null ? def.getLevelUp() : null;
    }

    public boolean isBoardOnlyLevelUp() {
        LevelUpSpec spec = getLevelUpSpec();
        return spec != null && spec.boardOnly();
    }

    public boolean isLeveled() {
        return leveled;
    }

    public int getLevelUpProgress() {
        return levelUpProgress;
    }

    public boolean canLevelUp() {
        return canLevelUp(this.levelUpProgress);
    }

    public boolean canLevelUp(int currentProgress) {
        LevelUpSpec spec = getLevelUpSpec();
        return !leveled
                && !isDead()
                && spec != null
                && currentProgress >= spec.threshold();
    }

    /**
     * Advances per-instance progress for boardOnly champions.
     * Returns true once threshold is met.
     */
    public boolean addLevelUpProgress(int delta) {
        if (delta <= 0 || leveled || isDead() || getZone() != BOARD) {
            return false;
        }
        LevelUpSpec spec = getLevelUpSpec();
        if (spec == null || !spec.boardOnly()) {
            return false;
        }
        levelUpProgress += delta;
        return levelUpProgress >= spec.threshold();
    }

    /**
     * Swaps the champion in place into its leveled form, preserving board slot,
     * isTapped, enteredThisTurn, attachedUpgrades, damage taken, and active modifiers.
     */
    public boolean levelUp(ChampionDefinition leveledForm) {
        if (leveled || isDead() || leveledForm == null) {
            return false;
        }
        ChampionDefinition oldDef = getDefinition();
        if (oldDef == null) {
            return false;
        }

        // Apply stat deltas so existing damage and active modifiers stay intact.
        int powerDelta = leveledForm.getPower() - oldDef.getPower();
        int healthDelta = leveledForm.getHealth() - oldDef.getHealth();
        this.power += powerDelta;
        this.maxHp += healthDelta;
        this.health += healthDelta;

        // Swap only base keywords from definitions; grantedKeywordCounts remain untouched.
        if (oldDef.getKeywords() != null) {
            for (String kw : oldDef.getKeywords()) {
                removeKeyword(kw);
            }
        }
        if (leveledForm.getKeywords() != null) {
            for (String kw : leveledForm.getKeywords()) {
                addKeyword(kw);
            }
        }

        this.definition = leveledForm;
        this.leveled = true;
        return true;
    }
}