package common;

import Model.CardSpecs.Aspect;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

public record ValidationResult(
        boolean valid,
        int totalCards,
        int requiredDeckSize,
        Set<Aspect> aspects,
        int maxAspects,
        List<String> errors
) {
    public ValidationResult {
        if(aspects == null || aspects.isEmpty())
            aspects = Set.of();
        else aspects = Collections.unmodifiableSet(EnumSet.copyOf(aspects));
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    public String summaryBanner() {
        String status = valid ? "VALID" : "INVALID";
        return String.format("%s: %d/%d Cards | Aspects: %d/%d",
                status, totalCards, requiredDeckSize, aspects.size(), maxAspects);
    }
}