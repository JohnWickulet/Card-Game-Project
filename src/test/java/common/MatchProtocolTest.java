package common;

import common.MatchProtocol.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class MatchProtocolTest {

    @Test
    void roundTripsStateSnapshotJsonWithoutLosingFields() {
        PermanentSnapshot baradDur = new PermanentSnapshot(
                1, "barad_dur", 0, 12, 12, 3, false, false, false, false, false,
                Set.of("GUARD"), List.of("golden_shield")
        );
        PlayerSnapshot self = new PlayerSnapshot(
                "Alice", 40, 40, 4, 4, 2, 38, 1, 0, false,
                List.of("gondor_soldier", "arcane_surge"),
                List.of("iron_shield"),
                List.of(),
                List.of(),
                List.of(baradDur)
        );
        PlayerSnapshot opp = new PlayerSnapshot(
                "Bob", 37, 40, 3, 4, 5, 35, 0, 0, false,
                List.of(), // opponent hand is never sent
                List.of(),
                List.of(),
                List.of(),
                List.of()
        );
        MatchStateSnapshot original = new MatchStateSnapshot(
                2, "ACTION", "PLAY", "Alice", "Bob", null, self, List.of(opp)
        );

        String wire = MatchProtocol.encodeState(original);
        assertTrue(wire.startsWith(MatchProtocol.STATE_PREFIX));

        MatchStateSnapshot decoded = MatchProtocol.decodeState(wire);
        assertEquals(original, decoded);
        assertTrue(decoded.opponents().getFirst().handCardIds().isEmpty());
        assertEquals(5, decoded.opponents().getFirst().handCount());
        assertEquals(Set.of("GUARD"), decoded.self().units().getFirst().keywords());
    }

    @Test
    void roundTripsPromptSnapshotJson() {
        MatchPromptSnapshot prompt = new MatchPromptSnapshot(
                "TARGET",
                "Choose a unit for DEAL_DAMAGE.",
                1, 1, false,
                List.of(
                        new PromptOption(1, "UNIT", "Orc Raider [Bob] (4/3)", "orc_raider", 7, "Bob", null),
                        new PromptOption(2, "UNIT", "Vanguard Knight [Alice] (4/5)", "vanguard_knight", 2, "Alice", null)
                )
        );

        String wire = MatchProtocol.encodePrompt(prompt);
        assertTrue(wire.startsWith(MatchProtocol.PROMPT_PREFIX));

        MatchPromptSnapshot decoded = MatchProtocol.decodePrompt(wire);
        assertEquals(prompt, decoded);
        assertEquals(7, decoded.options().getFirst().instanceId());
    }

    @Test
    void ignoresNonProtocolMessages() {
        assertNull(MatchProtocol.decodeState("ACTION [Round 1]: Alice passed."));
        assertNull(MatchProtocol.decodePrompt("LOBBY: Waiting for players."));
    }
}
