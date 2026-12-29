package Model;

import Model.CardSpecs.ActivatedAbilitySpec;
import Model.CardSpecs.Keywords;
import Model.CardSpecs.TriggerSpec;
import Utils.CombatResolver;

import java.util.*;

import static Model.CardSpecs.Zone.BOARD;

public class UnitInstance extends PermanentInstance {
    public int health;
    public int maxHp;
    public int power;

    private final Set<String> baseKeywords = new HashSet<>();
    private final Map<String, Integer> grantedKeywordCounts = new HashMap<>();
    private final List<UpgradeInstance> attachedUpgrades = new ArrayList<>();
    private boolean enteredThisTurn = true;
    private boolean tookDeathtouchDamage = false;

    public UnitInstance(UnitDefinition definition, PlayerInstance owner) {
        super(definition, BOARD, owner);
        this.health = definition.getHealth();
        this.maxHp = definition.getHealth();
        this.power = definition.getPower();
        if (definition.getKeywords() != null) {
            for (String keyword : definition.getKeywords()) {
                addKeyword(keyword);
            }
        }
        // Units enter play exhausted unless they have Haste.
        this.isTapped = !hasKeyword(Keywords.HASTE);
    }

    @Override
    public UnitDefinition getDefinition() {
        return (UnitDefinition) definition;
    }

    public int getMaxHp() {
        return maxHp;
    }

    // --- Abilities & triggers ------------------------------------------------

    @Override
    public List<TriggerSpec> getTriggers() {
        List<TriggerSpec> allTriggers = new ArrayList<>();
        UnitDefinition def = getDefinition();
        if (def != null && def.getTriggers() != null) {
            allTriggers.addAll(def.getTriggers());
        }
        for (UpgradeInstance upgrade : attachedUpgrades) {
            if (upgrade.getDefinition() instanceof UpgradeDefinition upDef
                    && upDef.getGrantedTriggers() != null) {
                allTriggers.addAll(upDef.getGrantedTriggers());
            }
        }
        return List.copyOf(allTriggers);
    }

    @Override
    public List<ActivatedAbilitySpec> getActivatedAbilities() {
        UnitDefinition def = getDefinition();
        return (def != null && def.getActivatedAbilities() != null)
                ? def.getActivatedAbilities()
                : List.of();
    }

    // --- Keywords ------------------------------------------------------------

    public Set<String> getKeywords() {
        Set<String> active = new HashSet<>(baseKeywords);
        active.addAll(grantedKeywordCounts.keySet());
        return Collections.unmodifiableSet(active);
    }

    public boolean hasKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return false;
        }
        String normalized = Keywords.normalize(keyword);
        return baseKeywords.contains(normalized) || grantedKeywordCounts.containsKey(normalized);
    }

    public void addKeyword(String keyword) {
        baseKeywords.add(Keywords.requireValid(keyword));
    }

    public void removeKeyword(String keyword) {
        if (keyword != null && !keyword.isBlank()) {
            baseKeywords.remove(Keywords.normalize(keyword));
        }
    }

    void addGrantedKeyword(String keyword) {
        String normalized = Keywords.requireValid(keyword);
        grantedKeywordCounts.merge(normalized, 1, Integer::sum);
    }

    void removeGrantedKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return;
        }
        String normalized = Keywords.normalize(keyword);
        grantedKeywordCounts.computeIfPresent(normalized, (k, count) -> count <= 1 ? null : count - 1);
    }

    public boolean isGuard() {
        return hasKeyword(Keywords.GUARD);
    }

    // --- Attached upgrades cleanup -------------------------------------------

    private void removeAttachedUpgrades(boolean exile) {
        List<UpgradeInstance> toRemove = new ArrayList<>(attachedUpgrades);
        attachedUpgrades.clear();
        for (UpgradeInstance upgrade : toRemove) {
            if (upgrade.getZone() == BOARD) {
                if (exile) {
                    upgrade.exileCard();
                } else {
                    upgrade.discardCard();
                }
            } else {
                upgrade.detach();
            }
        }
    }

    // --- Turn-entry state (HASTE / summoning sickness) -----------------------

    public boolean hasEnteredThisTurn() {
        return enteredThisTurn;
    }

    public void clearEnteredThisTurn() {
        this.enteredThisTurn = false;
    }

    // --- Damage, healing & death ---------------------------------------------

    public int takeDamage(int amount) {
        return takeDamage(amount, false);
    }

    public int takeDamage(int amount, boolean isDeathtouch) {
        if (amount <= 0) {
            return 0;
        }
        health -= amount;
        if (isDeathtouch) {
            tookDeathtouchDamage = true;
        }
        return amount;
    }

    public int heal(int amount) {
        if (amount <= 0 || health >= maxHp) {
            return 0;
        }
        int before = health;
        health = Math.min(health + amount, maxHp);
        return health - before;
    }

    public boolean isDead() {
        return health <= 0 || tookDeathtouchDamage;
    }

    // --- Combat --------------------------------------------------------------

    public boolean canAttack() {
        return CombatResolver.canAttack(this);
    }

    public boolean canAttack(UnitInstance target) {
        return CombatResolver.canAttack(this, target);
    }

    public boolean canAttack(PlayerInstance target) {
        return CombatResolver.canAttack(this, target);
    }

    public boolean attack(UnitInstance target) {
        return CombatResolver.resolveAttack(this, target).executed();
    }

    public boolean attack(PlayerInstance target) {
        return CombatResolver.resolveAttack(this, target).executed();
    }

    // --- Attached upgrades & zone-exit cleanup -------------------------------

    public List<UpgradeInstance> getAttachedUpgrades() {
        return List.copyOf(attachedUpgrades);
    }

    public void attachUpgrade(UpgradeInstance upgrade) {
        if (upgrade != null && !attachedUpgrades.contains(upgrade)) {
            attachedUpgrades.add(upgrade);
        }
    }

    public void detachUpgrade(UpgradeInstance upgrade) {
        attachedUpgrades.remove(upgrade);
    }

    @Override
    public void discardCard() throws IllegalArgumentException {
        super.discardCard();
        removeAttachedUpgrades(false);
    }

    @Override
    public void exileCard() throws IllegalArgumentException {
        super.exileCard();
        removeAttachedUpgrades(true);
    }
}