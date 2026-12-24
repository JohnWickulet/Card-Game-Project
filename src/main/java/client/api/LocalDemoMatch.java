package client.api;

import Model.*;
import client.ui.TabletopPanel;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Local interactive sandbox match session used to test TabletopPanel with your real
 * Neon saved decks until EchoServer/MatchManager networking is connected.
 */
public class LocalDemoMatch implements TabletopPanel.MatchActionListener {

    private final CardRegistry registry;
    private final Consumer<MatchView> onUpdate;
    private final Runnable onLeave;

    private final String myUsername;
    private final List<CardDefinition> myDeck = new ArrayList<>();
    private final List<CardDefinition> myHand = new ArrayList<>();
    private final List<CardDefinition> myDiscard = new ArrayList<>();
    private final List<BoardCardView> myArtifacts = new ArrayList<>();
    private final List<BoardCardView> myUnits = new ArrayList<>();

    private int myHp = 30;
    private int myTotalRes = 4;
    private int myCurRes = 4;

    private int roundNumber = 1;
    private String phase = "ACTION";
    private String actingPlayer;
    private String initiativeHolder;

    private final List<OpponentState> opponents = new ArrayList<>();
    private final List<String> logEntries = new ArrayList<>();
    private final AtomicInteger nextInstanceId = new AtomicInteger(1);

    private static final class OpponentState {
        final String name;
        int hp = 30;
        int curRes = 3;
        int totalRes = 3;
        int handCount = 5;
        int deckCount = 28;
        int discardCount = 0;
        final List<BoardCardView> artifacts = new ArrayList<>();
        final List<BoardCardView> units = new ArrayList<>();

        OpponentState(String name) {
            this.name = name;
        }
    }

    public LocalDemoMatch(
            String myUsername,
            DeckData chosenDeck,
            List<String> opponentNames,
            CardRegistry registry,
            Consumer<MatchView> onUpdate,
            Runnable onLeave
    ) {
        this.myUsername = myUsername;
        this.registry = registry;
        this.onUpdate = onUpdate;
        this.onLeave = onLeave;
        this.actingPlayer = myUsername;
        this.initiativeHolder = opponentNames.isEmpty() ? myUsername : opponentNames.getFirst();

        // Expand real deck cards & shuffle
        if (chosenDeck != null) {
            for (Map.Entry<String, Integer> entry : chosenDeck.cards().entrySet()) {
                try {
                    CardDefinition def = registry.get(entry.getKey());
                    for (int i = 0; i < entry.getValue(); i++) myDeck.add(def);
                } catch (NoSuchElementException ignored) {
                }
            }
        }
        Collections.shuffle(myDeck);

        // Draw up to 7 starting cards
        for (int i = 0; i < 7 && !myDeck.isEmpty(); i++) {
            myHand.add(myDeck.removeFirst());
        }

        // Seed opponents with sample board cards so the UI is immediately rich to test
        for (String oppName : opponentNames) {
            OpponentState opp = new OpponentState(oppName);
            tryAddSamplePermanent(opp.units, "vanguard_knight");
            tryAddSamplePermanent(opp.units, "orc_raider");
            tryAddSamplePermanent(opp.artifacts, "obsidian_spire");
            opponents.add(opp);
        }

        logEntries.add("[MATCH] Started with deck '" + (chosenDeck != null ? chosenDeck.name() : "Demo") + "'.");
        logEntries.add("[R1] Drew " + myHand.size() + " starting cards. Hover hand to expand; left-click to play; right-click to preview!");
    }

    public void pushState() {
        emitUpdate();
    }

    private void tryAddSamplePermanent(List<BoardCardView> list, String cardId) {
        try {
            CardDefinition def = registry.get(cardId);
            list.add(BoardCardView.fromDefinition(nextInstanceId.getAndIncrement(), def));
        } catch (NoSuchElementException ignored) {
        }
    }

    @Override
    public void onPlayCard(int handIndex, CardDefinition card) {
        if (handIndex < 0 || handIndex >= myHand.size()) return;
        if (card.getCost() > myCurRes) {
            logEntries.add("[INFO] Not enough resources to play " + card.getName()
                    + " (needs " + card.getCost() + ", have " + myCurRes + "). Press Pass to gain resources!");
            emitUpdate();
            return;
        }

        myHand.remove(handIndex);
        myCurRes -= card.getCost();

        if (card instanceof ArtifactDefinition) {
            myArtifacts.add(BoardCardView.fromDefinition(nextInstanceId.getAndIncrement(), card));
            logEntries.add("[R" + roundNumber + "] " + myUsername + " deployed artifact " + card.getName() + ".");
        } else if (card instanceof UnitDefinition) {
            myUnits.add(BoardCardView.fromDefinition(nextInstanceId.getAndIncrement(), card));
            logEntries.add("[R" + roundNumber + "] " + myUsername + " played " + card.getName() + " onto the board.");
        } else {
            myDiscard.add(card);
            logEntries.add("[R" + roundNumber + "] " + myUsername + " cast " + card.getName() + ".");
        }
        emitUpdate();
    }

    @Override
    public void onPass() {
        logEntries.add("[R" + roundNumber + "] " + myUsername + " passed.");
        roundNumber++;
        myTotalRes = Math.min(10, myTotalRes + 1);
        myCurRes = myTotalRes;

        if (!myDeck.isEmpty()) {
            CardDefinition drawn = myDeck.removeFirst();
            myHand.add(drawn);
            logEntries.add("[R" + roundNumber + "] Regroup: Resources refilled (" + myCurRes + "/" + myTotalRes + "), drew " + drawn.getName() + ".");
        } else {
            logEntries.add("[R" + roundNumber + "] Regroup: Resources refilled (" + myCurRes + "/" + myTotalRes + "). Deck empty.");
        }

        for (OpponentState opp : opponents) {
            opp.totalRes = Math.min(10, opp.totalRes + 1);
            opp.curRes = opp.totalRes;
        }
        emitUpdate();
    }

    @Override
    public void onTakeInitiative() {
        initiativeHolder = myUsername;
        logEntries.add("[R" + roundNumber + "] " + myUsername + " claimed Initiative!");
        emitUpdate();
    }

    @Override
    public void onSendChat(String message) {
        logEntries.add(myUsername + ": " + message);
        emitUpdate();
    }

    @Override
    public void onLeaveMatch() {
        if (onLeave != null) onLeave.run();
    }

    private void emitUpdate() {
        PlayerBoardView selfView = new PlayerBoardView(
                myUsername, myHp, 30, myCurRes, myTotalRes,
                myHand.size(), myDeck.size(), myDiscard.size(),
                myHp <= 0, myArtifacts, myUnits, myDiscard
        );

        List<PlayerBoardView> oppViews = new ArrayList<>();
        for (OpponentState opp : opponents) {
            oppViews.add(new PlayerBoardView(
                    opp.name, opp.hp, 30, opp.curRes, opp.totalRes,
                    opp.handCount, opp.deckCount, opp.discardCount,
                    opp.hp <= 0, opp.artifacts, opp.units
            ));
        }

        onUpdate.accept(new MatchView(
                roundNumber, phase, actingPlayer, initiativeHolder,
                selfView, oppViews, myHand, logEntries
        ));
    }
}
