package client.api;

import common.ValidationResult;

public record SaveDeckResponse(
        boolean saved,
        DeckData deck,
        ValidationResult validation
) {
}
