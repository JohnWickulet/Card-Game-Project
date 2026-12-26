package org.example;

import Model.CardRegistry;
import Model.CardSpecs.Zone;
import Model.PlayerInstance;
import Model.UnitDefinition;
import Model.UnitInstance;
import Model.UpgradeDefinition;
import Model.UpgradeInstance;

import java.io.IOException;
import java.nio.file.Path;

public class Main {
    static void main() throws IOException {
        CardRegistry registry = new CardRegistry();
        registry.loadFromDirectory(Path.of("src/main/resources/cards"));

        // Make sure these IDs match the "id" fields inside your JSON files.
        UnitDefinition soldierDef = (UnitDefinition) registry.get("gondor_soldier");
        UpgradeDefinition shieldDef = (UpgradeDefinition) registry.get("golden_shield");

        // PlayerInstance's constructor doesn't dereference deck, so null works for a quick check.
        PlayerInstance player = new PlayerInstance(null, "Tester");

        UnitInstance soldier = new UnitInstance(soldierDef, player);
        player.board.add(soldier);

        System.out.println("=== Before Golden Shield ===");
        System.out.println("Stats: " + soldier.power + "/" + soldier.health + " (maxHp=" + soldier.getMaxHp() + ")");
        System.out.println("Keywords: " + soldier.getKeywords());
        System.out.println("isGuard(): " + soldier.isGuard());

        // Passing Zone.BOARD and soldier automatically calls attachTo(soldier).
        UpgradeInstance goldenShield = new UpgradeInstance(shieldDef, Zone.BOARD, player, soldier);
        player.board.add(goldenShield);

        System.out.println("\n=== After Attaching Golden Shield ===");
        System.out.println("Stats: " + soldier.power + "/" + soldier.health + " (maxHp=" + soldier.getMaxHp() + ")");
        System.out.println("Keywords: " + soldier.getKeywords());
        System.out.println("isGuard(): " + soldier.isGuard());
        System.out.println("Shield attached: " + goldenShield.isAttached()
                + ", active modifiers: " + goldenShield.getActiveModifiers().size()
                + ", unit upgrades: " + soldier.getAttachedUpgrades().size());

        // Optional detach check: drop to 4 HP (or lower), then discard the shield.
        int damageToTake = Math.max(0, soldier.health - 4);
        soldier.takeDamage(damageToTake);
        goldenShield.discardCard();

        System.out.println("\n=== After Taking " + damageToTake + " Damage & Discarding Golden Shield ===");
        System.out.println("Stats: " + soldier.power + "/" + soldier.health + " (maxHp=" + soldier.getMaxHp() + ")");
        System.out.println("Keywords: " + soldier.getKeywords());
        System.out.println("isGuard(): " + soldier.isGuard());
        System.out.println("isDead(): " + soldier.isDead());
        System.out.println("Shield attached: " + goldenShield.isAttached()
                + ", unit upgrades: " + soldier.getAttachedUpgrades().size()
                + ", discard size: " + player.discard.size());
    }
}