package common;

import common.CardSpecs.Aspect;
import common.CardSpecs.CardType;
import common.CardSpecs.Duration;
import common.CardSpecs.EffectSpec;
import common.CardSpecs.TriggerSpec;
import common.CardSpecs.Zone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.NoSuchElementException;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CardRegistryTest {

    private static final Path STARTER_CARDS_DIR = Path.of("src/main/resources/cards");

    @Test
    void loadsAllStarterCardsAndForgeStyleAbilities() throws Exception {
        CardRegistry registry = new CardRegistry();
        registry.loadFromDirectory(STARTER_CARDS_DIR);

        assertEquals(10, registry.getAll().size());
        assertEquals(9, registry.getCollectible().size());

        // Champion with chained Round End trigger + 19-unit-death Level Up
        ChampionDefinition baradDur = assertInstanceOf(ChampionDefinition.class, registry.get("barad_dur"));
        assertEquals("Barad-Dur", baradDur.getName());
        assertEquals(CardType.CHAMPION, baradDur.getCardType());
        assertEquals(7, baradDur.getCost());
        assertEquals(0, baradDur.getPower());
        assertEquals(12, baradDur.getHealth());
        assertEquals(Set.of(Aspect.BLACK), baradDur.getAspects());

        assertNotNull(baradDur.getLevelUp());
        assertEquals("CHANGES_ZONE", baradDur.getLevelUp().mode());
        assertEquals(Zone.BOARD, baradDur.getLevelUp().origin());
        assertEquals(Zone.DISCARD, baradDur.getLevelUp().destination());
        assertEquals("UNIT", baradDur.getLevelUp().validCard());
        assertEquals(19, baradDur.getLevelUp().threshold());
        assertEquals("awakened_barad_dur", baradDur.getLevelUp().leveledFormId());

        assertEquals(1, baradDur.getTriggers().size());
        TriggerSpec roundEnd = baradDur.getTriggers().getFirst();
        assertEquals("PHASE", roundEnd.mode());
        assertEquals("ROUND_END", roundEnd.phase());
        assertEquals(Set.of(Zone.BOARD), roundEnd.triggerZones());

        EffectSpec sacrifice = roundEnd.execute();
        assertEquals("SACRIFICE", sacrifice.api());
        assertEquals("UNIT.OTHER+YOU_CTRL", sacrifice.validTarget());
        assertEquals(1, sacrifice.amount());

        EffectSpec healSelf = sacrifice.onSuccess();
        assertNotNull(healSelf);
        assertEquals("HEAL", healSelf.api());
        assertEquals("SELF", healSelf.defined());
        assertEquals(3, healSelf.amount());

        EffectSpec healPlayer = healSelf.subAbility();
        assertNotNull(healPlayer);
        assertEquals("HEAL", healPlayer.api());
        assertEquals("YOU", healPlayer.defined());
        assertEquals(3, healPlayer.amount());

        // Non-collectible leveled form
        ChampionDefinition awakened = assertInstanceOf(ChampionDefinition.class, registry.get("awakened_barad_dur"));
        assertFalse(awakened.isCollectible());
        assertEquals(5, awakened.getPower());
        assertEquals(15, awakened.getHealth());
        assertNull(awakened.getLevelUp());

        // Unit with Forge-style ETB ChangesZone trigger
        UnitDefinition orc = assertInstanceOf(UnitDefinition.class, registry.get("orc_raider"));
        assertEquals("CHANGES_ZONE", orc.getTriggers().getFirst().mode());
        assertEquals(Zone.BOARD, orc.getTriggers().getFirst().destination());

        // Unit with structured CostSpec activated ability
        UnitDefinition medic = assertInstanceOf(UnitDefinition.class, registry.get("field_medic"));
        assertEquals(1, medic.getActivatedAbilities().size());
        assertEquals(1, medic.getActivatedAbilities().getFirst().cost().resources());
        assertTrue(medic.getActivatedAbilities().getFirst().cost().exhaust());
        assertEquals("HEAL", medic.getActivatedAbilities().getFirst().execute().api());

        // Upgrade with WHILE_ATTACHED modifiers
        UpgradeDefinition pauldrons = assertInstanceOf(UpgradeDefinition.class, registry.get("steel_pauldrons"));
        assertEquals("UNIT.YOU_CTRL", pauldrons.getTargetFilter());
        assertEquals(2, pauldrons.getModifiers().size());
        assertEquals(Duration.WHILE_ATTACHED, pauldrons.getModifiers().getFirst().duration());

        // Artifact with PHASE trigger
        ArtifactDefinition spire = assertInstanceOf(ArtifactDefinition.class, registry.get("obsidian_spire"));
        assertEquals("PHASE", spire.getTriggers().getFirst().mode());
        assertEquals("ROUND_START", spire.getTriggers().getFirst().phase());

        // Events
        EventDefinition surge = assertInstanceOf(EventDefinition.class, registry.get("arcane_surge"));
        assertEquals("DEAL_DAMAGE", surge.getEffects().getFirst().api());
        assertEquals(3, surge.getEffects().getFirst().amount());

        EventDefinition shield = assertInstanceOf(EventDefinition.class, registry.get("iron_shield"));
        assertEquals("BUFF", shield.getEffects().getFirst().api());
        assertEquals(Duration.END_OF_ROUND, shield.getEffects().getFirst().duration());
    }

    @Test
    void throwsOnUnknownCardId() throws Exception {
        CardRegistry registry = new CardRegistry();
        registry.loadFromDirectory(STARTER_CARDS_DIR);

        assertThrows(NoSuchElementException.class, () -> registry.get("non_existent_card"));
    }

    @Test
    void rejectsDuplicateCardIds(@TempDir Path tempDir) throws Exception {
        String unitJson = """
                {
                  "id": "dup_unit",
                  "name": "Duplicate Unit",
                  "cardType": "UNIT",
                  "cost": 1,
                  "aspects": ["RED"],
                  "power": 1,
                  "health": 1
                }
                """;
        Files.writeString(tempDir.resolve("a.json"), unitJson);
        Files.writeString(tempDir.resolve("b.json"), unitJson);

        CardRegistry registry = new CardRegistry();
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> registry.loadFromDirectory(tempDir)
        );
        assertTrue(ex.getMessage().contains("Duplicate card id"));
    }

    @Test
    void rejectsChampionWithMissingLeveledForm(@TempDir Path tempDir) throws Exception {
        String brokenChampion = """
                {
                  "id": "orphan_champ",
                  "name": "Orphan Champion",
                  "cardType": "CHAMPION",
                  "cost": 5,
                  "aspects": ["BLACK"],
                  "power": 3,
                  "health": 6,
                  "levelUp": {
                    "mode": "CHANGES_ZONE",
                    "origin": "BOARD",
                    "destination": "DISCARD",
                    "validCard": "UNIT",
                    "threshold": 5,
                    "leveledFormId": "missing_leveled_form"
                  }
                }
                """;
        Files.writeString(tempDir.resolve("orphan_champ.json"), brokenChampion);

        CardRegistry registry = new CardRegistry();
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> registry.loadFromDirectory(tempDir)
        );
        assertTrue(ex.getMessage().contains("missing_leveled_form"));
    }
}
