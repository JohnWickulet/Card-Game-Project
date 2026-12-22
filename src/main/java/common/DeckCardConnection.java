package common;

public class DeckCardConnection {
    private int deck_id;
    private String card_id;
    private int quantity;

    public DeckCardConnection() {}

    public DeckCardConnection(int deck_id, String card_id, int quantity) {
        this.deck_id = deck_id;
        this.card_id = card_id;
        this.quantity = quantity;
    }

    public int getDeck_id() { return deck_id; }
    public String getCard_id() { return card_id; }
    public int getQuantity() { return quantity; }

    public void setDeck_id(int deck_id) { this.deck_id = deck_id; }
    public void setCard_id(String card_id) { this.card_id = card_id; }
    public void setQuantity(int quantity) { this.quantity = quantity; }
}
