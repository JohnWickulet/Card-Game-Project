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
    private final String myDeckName;
    private final String myPortraitImage;
    private final Set<CardSpecs.Aspect> myDeckAspects = new LinkedHashSet<>();
    private final List<ChampionDefinition> myDeckChampions = new ArrayList<>();
    private int demoUnitsDied = 0;
    private final List<CardDefinition> myDeck = new ArrayList<>();
    private final List<CardDefinition> myHand = new ArrayList<>();
    private final List<CardDefinition> myDiscard = new ArrayList<>();
    private final List<CardDefinition> myExile = new ArrayList<>();
    private final List<BoardCardView> myArtifacts = new ArrayList<>();
    private final List<BoardCardView> myUnits = new ArrayList<>();

    private int myHp = 40;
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
        final boolean isBot;
        String portraitImage;
        int hp = 40;
        int curRes = 3;
        int totalRes = 3;
        int handCount = 5;
        int deckCount = 28;
        int discardCount = 0;
        final List<BoardCardView> artifacts = new ArrayList<>();
        final List<BoardCardView> units = new ArrayList<>();

        OpponentState(String name) {
            this.name = name;
            this.isBot = name != null && name.toLowerCase().contains("bot");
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
        this.myDeckName = (chosenDeck != null && chosenDeck.name() != null && !chosenDeck.name().isBlank())
                ? chosenDeck.name()
                : "Starter Deck";
        this.registry = registry;
        this.onUpdate = onUpdate;
        this.onLeave = onLeave;
        this.actingPlayer = myUsername;
        this.initiativeHolder = opponentNames.isEmpty() ? myUsername : opponentNames.getFirst();

        // Pick portrait image from deck's cover card, or first Champion / card with art
        String coverImg = null;
        if (chosenDeck != null && chosenDeck.coverCardId() != null) {
            try {
                coverImg = registry.get(chosenDeck.coverCardId()).getImage();
            } catch (NoSuchElementException ignored) {
            }
        }

        // Expand real deck cards & shuffle
        if (chosenDeck != null) {
            if (chosenDeck.aspects() != null) {
                myDeckAspects.addAll(chosenDeck.aspects());
            }
            for (Map.Entry<String, Integer> entry : chosenDeck.cards().entrySet()) {
                try {
                    CardDefinition def = registry.get(entry.getKey());
                    if (def.getAspects() != null) myDeckAspects.addAll(def.getAspects());
                    if (def instanceof ChampionDefinition champ && champ.getLevelUp() != null) {
                        myDeckChampions.add(champ);
                    }
                    if (coverImg == null && def instanceof ChampionDefinition && def.getImage() != null) {
                        coverImg = def.getImage();
                    }
                    for (int i = 0; i < entry.getValue(); i++) myDeck.add(def);
                } catch (NoSuchElementException ignored) {
                }
            }
        }
        if (coverImg == null) {
            try {
                coverImg = registry.get("barad_dur").getImage();
            } catch (NoSuchElementException ignored) {
            }
        }
        this.myPortraitImage = coverImg;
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
            opp.portraitImage = coverImg;
            opponents.add(opp);
        }

        logEntries.add("[MATCH] Started with deck '" + myDeckName + "'.");
        logEntries.add("[R1] Drew " + myHand.size() + " starting cards. Hover hand to expand; drag cards onto the battlefield to play; right-click to preview!");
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
    public void onPlayCard(int handIndex, CardDefinition card, TabletopPanel.TargetSelection target) {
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
        } else if (card instanceof UnitDefinition unit) {
            myUnits.add(BoardCardView.fromDefinition(nextInstanceId.getAndIncrement(), card));
            logEntries.add("[R" + roundNumber + "] " + myUsername + " played " + card.getName() + " onto the board.");
            // Resolve simple ETB triggers in local demo (e.g. Orc Raider deals 1 damage to each opponent)
            if (unit.getTriggers() != null) {
                for (CardSpecs.TriggerSpec tr : unit.getTriggers()) {
                    if ("CHANGES_ZONE".equals(tr.mode()) && tr.destination() == CardSpecs.Zone.BOARD && tr.execute() != null) {
                        CardSpecs.EffectSpec eff = tr.execute();
                        if ("DEAL_DAMAGE".equals(eff.api()) && "ALL_OPPONENTS".equals(eff.defined())) {
                            for (OpponentState opp : opponents) {
                                opp.hp = Math.max(0, opp.hp - eff.amount());
                            }
                            logEntries.add("[R" + roundNumber + "] " + card.getName()
                                    + " dealt " + eff.amount() + " damage to each opponent.");
                        }
                    }
                }
            }
        } else if (card instanceof UpgradeDefinition upgrade) {
            applyUpgradeToTarget(upgrade, target);
            logEntries.add("[R" + roundNumber + "] " + myUsername + " attached " + card.getName()
                    + (target != null ? " to " + target.displayName() : "") + ".");
        } else if (card instanceof EventDefinition event) {
            myDiscard.add(card);
            applyEventToTarget(event, target);
        } else {
            myDiscard.add(card);
            logEntries.add("[R" + roundNumber + "] " + myUsername + " cast " + card.getName() + ".");
        }
        emitUpdate();
    }

    private void applyUpgradeToTarget(UpgradeDefinition upgrade, TabletopPanel.TargetSelection target) {
        if (target == null || target.instanceId() == null) return;
        int powerDelta = 0;
        int healthDelta = 0;
        if (upgrade.getModifiers() != null) {
            for (CardSpecs.ModifierSpec m : upgrade.getModifiers()) {
                if ("POWER".equalsIgnoreCase(m.stat())) powerDelta += m.value();
                if ("HEALTH".equalsIgnoreCase(m.stat())) healthDelta += m.value();
            }
        }
        Set<String> granted = upgrade.getGrantedKeywords() != null ? upgrade.getGrantedKeywords() : Set.of();
        mutateUnitOnBoard(target.instanceId(), powerDelta, healthDelta, healthDelta, 0, granted, upgrade.getId());
    }

    private void applyEventToTarget(EventDefinition event, TabletopPanel.TargetSelection target) {
        String targetSuffix = target != null ? " targeting " + target.displayName() : "";
        logEntries.add("[R" + roundNumber + "] " + myUsername + " cast " + event.getName() + targetSuffix + ".");

        if (event.getEffects() == null) return;
        for (CardSpecs.EffectSpec eff : event.getEffects()) {
            if (eff == null) continue;
            if ("DEAL_DAMAGE".equals(eff.api()) && target != null) {
                if (target.kind() == TabletopPanel.TargetSelection.TargetKind.PLAYER) {
                    if (myUsername.equals(target.ownerUsername())) {
                        myHp = Math.max(0, myHp - eff.amount());
                    } else {
                        for (OpponentState opp : opponents) {
                            if (opp.name.equals(target.ownerUsername())) {
                                opp.hp = Math.max(0, opp.hp - eff.amount());
                            }
                        }
                    }
                    logEntries.add("[R" + roundNumber + "] " + event.getName()
                            + " dealt " + eff.amount() + " damage to " + target.displayName() + ".");
                } else if (target.instanceId() != null) {
                    boolean died = mutateUnitOnBoard(target.instanceId(), 0, 0, 0, eff.amount(), Set.of(), null);
                    logEntries.add("[R" + roundNumber + "] " + target.displayName() + " took " + eff.amount()
                            + " damage" + (died ? " and was destroyed!" : "."));
                }
            } else if ("BUFF".equals(eff.api()) && target != null && target.instanceId() != null) {
                int pDelta = "POWER".equalsIgnoreCase(eff.stat()) ? eff.amount() : 0;
                int hDelta = "HEALTH".equalsIgnoreCase(eff.stat()) ? eff.amount() : 0;
                Set<String> kw = (pDelta == 0 && hDelta == 0 && eff.stat() != null) ? Set.of(eff.stat()) : Set.of();
                mutateUnitOnBoard(target.instanceId(), pDelta, hDelta, hDelta, 0, kw, null);
                logEntries.add("[R" + roundNumber + "] " + target.displayName() + " gained +"
                        + eff.amount() + " " + eff.stat() + ".");
            }
        }
    }

    private boolean mutateUnitOnBoard(
            int instanceId,
            int powerDelta,
            int healthDelta,
            int maxHpDelta,
            int damage,
            Set<String> addKeywords,
            String attachUpgradeId
    ) {
        if (mutateUnitInList(myUnits, myDiscard, instanceId, powerDelta, healthDelta, maxHpDelta, damage, addKeywords, attachUpgradeId)) {
            return true;
        }
        for (OpponentState opp : opponents) {
            if (mutateUnitInList(opp.units, null, instanceId, powerDelta, healthDelta, maxHpDelta, damage, addKeywords, attachUpgradeId)) {
                opp.discardCount++;
                return true;
            }
        }
        return false;
    }

    private boolean mutateUnitInList(
            List<BoardCardView> list,
            List<CardDefinition> discardPile,
            int instanceId,
            int powerDelta,
            int healthDelta,
            int maxHpDelta,
            int damage,
            Set<String> addKeywords,
            String attachUpgradeId
    ) {
        for (int i = 0; i < list.size(); i++) {
            BoardCardView cur = list.get(i);
            if (cur.instanceId() != instanceId) continue;

            int newPower = (cur.livePower() != null ? cur.livePower() : 0) + powerDelta;
            int newMaxHp = (cur.maxHealth() != null ? cur.maxHealth() : 0) + maxHpDelta;
            int newHealth = (cur.liveHealth() != null ? cur.liveHealth() : 0) + healthDelta - damage;

            Set<String> kws = new LinkedHashSet<>(cur.extraKeywords());
            if (addKeywords != null) kws.addAll(addKeywords);

            List<String> upgrades = new ArrayList<>(cur.attachedUpgradeIds());
            if (attachUpgradeId != null && !attachUpgradeId.isBlank()) {
                upgrades.add(attachUpgradeId);
            }

            if (newHealth <= 0) {
                list.remove(i);
                if (discardPile != null) discardPile.add(cur.card());
                demoUnitsDied++;
                checkDemoChampionLevelUps();
                return true; // unit died
            }

            list.set(i, new BoardCardView(
                    cur.instanceId(), cur.card(), newPower, newHealth, newMaxHp,
                    cur.levelProgress(), cur.exhausted(), kws,
                    cur.canAttack(), cur.hasUsableAbility(), cur.leveled(), upgrades
            ));
            return false;
        }
        return false;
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

    private void checkDemoChampionLevelUps() {
        for (int i = 0; i < myUnits.size(); i++) {
            BoardCardView cur = myUnits.get(i);
            if (cur.card() instanceof ChampionDefinition champ && !cur.leveled() && champ.getLevelUp() != null) {
                CardSpecs.LevelUpSpec spec = champ.getLevelUp();
                if (demoUnitsDied >= spec.threshold() && spec.leveledFormId() != null) {
                    try {
                        ChampionDefinition leveled = (ChampionDefinition) registry.get(spec.leveledFormId());
                        int pDelta = leveled.getPower() - champ.getPower();
                        int hDelta = leveled.getHealth() - champ.getHealth();
                        myUnits.set(i, new BoardCardView(
                                cur.instanceId(), leveled,
                                (cur.livePower() != null ? cur.livePower() : champ.getPower()) + pDelta,
                                (cur.liveHealth() != null ? cur.liveHealth() : champ.getHealth()) + hDelta,
                                (cur.maxHealth() != null ? cur.maxHealth() : champ.getHealth()) + hDelta,
                                spec.threshold(), cur.exhausted(), cur.extraKeywords(),
                                cur.canAttack(), !leveled.getActivatedAbilities().isEmpty(), true
                        ));
                        logEntries.add("[LEVEL UP] " + champ.getName() + " leveled up into " + leveled.getName() + "!");
                    } catch (Exception ignored) {}
                }
            }
        }
    }

    private void emitUpdate() {
        List<PlayerBoardView.ChampionProgressView> champProgress = new ArrayList<>();
        for (ChampionDefinition base : myDeckChampions) {
            CardSpecs.LevelUpSpec spec = base.getLevelUp();
            int threshold = spec != null ? spec.threshold() : 0;
            String leveledId = spec != null ? spec.leveledFormId() : null;
            boolean leveled = myUnits.stream().anyMatch(u ->
                    u.leveled() && leveledId != null && leveledId.equals(u.card().getId()));
            int prog = Math.min(threshold, demoUnitsDied);
            champProgress.add(new PlayerBoardView.ChampionProgressView(
                    base.getId(), (leveled && leveledId != null) ? leveledId : base.getId(),
                    prog, threshold, leveled
            ));
        }

        PlayerBoardView selfView = new PlayerBoardView(
                myUsername, myHp, 40, myCurRes, myTotalRes,
                myHand.size(), myDeck.size(), myDiscard.size(),
                myHp <= 0, myArtifacts, myUnits, myDiscard, myExile,
                myPortraitImage, myDeckName, false, myDeckAspects, champProgress
        );

        List<PlayerBoardView> oppViews = new ArrayList<>();
        for (OpponentState opp : opponents) {
            oppViews.add(new PlayerBoardView(
                    opp.name, opp.hp, 40, opp.curRes, opp.totalRes,
                    opp.handCount, opp.deckCount, opp.discardCount,
                    opp.hp <= 0, opp.artifacts, opp.units, List.of(), List.of(),
                    opp.portraitImage, null, opp.isBot
            ));
        }

        // Check if match ended (player or all opponents defeated)
        String winner = null;
        boolean anyOppAlive = opponents.stream().anyMatch(o -> o.hp > 0);
        if (myHp <= 0 && !anyOppAlive) {
            phase = "END";
            winner = "DRAW";
        } else if (myHp <= 0) {
            phase = "END";
            winner = opponents.stream().filter(o -> o.hp > 0).map(o -> o.name).findFirst().orElse("Opponent");
        } else if (!opponents.isEmpty() && !anyOppAlive) {
            phase = "END";
            winner = myUsername;
        }

        onUpdate.accept(new MatchView(
                roundNumber, phase, actingPlayer, initiativeHolder,
                selfView, oppViews, myHand, logEntries, winner
        ));
    }
}
