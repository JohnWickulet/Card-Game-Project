package CustomExceptions;

public class InsufficientManaException extends IllegalArgumentException {
    public InsufficientManaException(String cardId) {
        super("Not enough resources necessary to play " + cardId);
    }
}
