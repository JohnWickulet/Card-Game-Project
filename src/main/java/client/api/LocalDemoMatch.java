package client.api;

import Model.*;
import Model.CardSpecs.Aspect;
import Model.CardSpecs.Duration;
import Model.CardSpecs.EffectSpec;
import Model.CardSpecs.Keywords;
import Model.CardSpecs.LevelUpSpec;
import Model.CardSpecs.ModifierSpec;
import Model.CardSpecs.TriggerSpec;
import Model.CardSpecs.Zone;
import client.ui.TabletopPanel;
import common.MatchProtocol.AttackEventSnapshot;
import server.db.MatchResultRecorder;

import javax.swing.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Complete playable local VS Bots match engine (Easy / Medium / Hard) with:
 * - Real unit combat (GUARD, SABOTEUR, FLYING, REACH, FIRST_STRIKE, DOUBLE_STRIKE, DEATHTOUCH, TRAMPLE, LIFELINK capped at 40 HP)
 * - Continuous board auras (e.g. Aragorn +1|+1 / +2|+1 & Trample)
 * - Round Start / Round End / ETB / Death triggers & Champion Level-Ups (CHANGES_ZONE, ATTACK, BOARD_COUNT, PHASE)
 * - Stepped AI bot turns (550ms pacing) with Easy / Medium / Hard decision-making
 * - Automatic win/loss persistence to Neon PostgreSQL when the match finishes
 */
public class LocalDemoMatch implements TabletopPanel.MatchActionListener {

    private static final int MAX_PLAYER_HP = 40;
    private static final int STARTING_RESOURCES = 3;
    private static final int MAX_RESOURCES = 10;

    private enum Difficulty { EASY, MEDIUM, HARD }

    private final CardRegistry registry;
    private final Consumer<MatchView> onUpdate;
    private final Consumer<AttackEventSnapshot> onAttackEvent;
    private final Runnable onLeave;
    private final Random rng = new Random();
    private final AtomicInteger nextInstanceId = new AtomicInteger(1);

    private final SideState self;
    private final List<SideState> opponents = new ArrayList<>();
    private final List<String> logEntries = new ArrayList<>();

    private int roundNumber = 1;
    private String phase = "ACTION";
    private String actingPlayer;
    private String initiativeHolder;
    private String winner = null;
    private boolean resultRecorded = false;
    private int globalUnitsDied = 0;

    private javax.swing.Timer botStepTimer;
    private int currentBotIdx = 0;
    private int botActionsRemaining = 0;
    private boolean matchClosed = false;

    private static final class LivePermanent {
        final int instanceId;
        CardDefinition card;
        int permPowerBonus = 0;
        int permHealthBonus = 0;
        int roundPowerBonus = 0;
        int roundHealthBonus = 0;
        int damageTaken = 0;
        boolean exhausted = false;
        boolean enteredThisTurn = true;
        boolean leveled = false;
        boolean tookDeathtouch = false;
        int boardProgress = 0;
        final Set<String> extraKeywords = new LinkedHashSet<>();
        final List<String> attachedUpgradeIds = new ArrayList<>();

        LivePermanent(int instanceId, CardDefinition card) {
            this.instanceId = instanceId;
            this.card = card;
        }

        boolean isUnit() {
            return card instanceof UnitDefinition;
        }
    }

    private static final class SideState {
        final String username;
        final boolean isBot;
        final Difficulty difficulty;
        final String deckName;
        String portraitImage;
        final Set<Aspect> deckAspects = new LinkedHashSet<>();
        final List<ChampionDefinition> deckChampions = new ArrayList<>();

        int hp = MAX_PLAYER_HP;
        int totalResources = STARTING_RESOURCES;
        int curResources = STARTING_RESOURCES;
        int alliesPlayedCount = 0;

        final List<CardDefinition> deck = new ArrayList<>();
        final List<CardDefinition> hand = new ArrayList<>();
        final List<CardDefinition> discard = new ArrayList<>();
        final List<CardDefinition> exile = new ArrayList<>();
        final List<LivePermanent> artifacts = new ArrayList<>();
        final List<LivePermanent> units = new ArrayList<>();

        SideState(String username, boolean isBot, Difficulty difficulty, String deckName) {
            this.username = username;
            this.isBot = isBot;
            this.difficulty = difficulty;
            this.deckName = deckName;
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
        this(myUsername, chosenDeck, opponentNames, registry, onUpdate, null, onLeave);
    }

    public LocalDemoMatch(
            String myUsername,
            DeckData chosenDeck,
            List<String> opponentNames,
            CardRegistry registry,
            Consumer<MatchView> onUpdate,
            Consumer<AttackEventSnapshot> onAttackEvent,
            Runnable onLeave
    ) {
        this.registry = registry;
        this.onUpdate = onUpdate;
        this.onAttackEvent = onAttackEvent;
        this.onLeave = onLeave;

        String myDeckName = (chosenDeck != null && chosenDeck.name() != null && !chosenDeck.name().isBlank())
                ? chosenDeck.name() : "Starter Deck";
        this.self = new SideState(myUsername, false, Difficulty.MEDIUM, myDeckName);
        populatePlayerDeck(self, chosenDeck);

        for (int i = 0; i < opponentNames.size(); i++) {
            String oppName = opponentNames.get(i);
            Difficulty diff = parseDifficulty(oppName);
            SideState bot = new SideState(oppName, true, diff, (i % 2 == 0) ? "Mordor Raiders" : "Citadel Knights");
            buildBotDeck(bot, i % 2 == 0);
            opponents.add(bot);
        }

        this.actingPlayer = myUsername;
        this.initiativeHolder = opponents.isEmpty() ? myUsername : opponents.getFirst().username;

        // Draw starting hands (5 cards so you start ready to play immediately)
        drawInitialHand(self, 6);
        for (SideState bot : opponents) {
            drawInitialHand(bot, 5);
        }

        logEntries.add("[MATCH] Started VS " + String.join(", ", opponentNames) + " with '" + myDeckName + "'.");
        logEntries.add("[R1] Drag glowing cards onto the field to play. Left-click ready units to attack or use abilities!");
    }

    public void pushState() {
        emitUpdate();
    }

    // -------------------------------------------------------------------------
    // Deck Initialization
    // -------------------------------------------------------------------------
    private void populatePlayerDeck(SideState side, DeckData chosenDeck) {
        String coverImg = null;
        if (chosenDeck != null && chosenDeck.coverCardId() != null) {
            try { coverImg = registry.get(chosenDeck.coverCardId()).getImage(); } catch (Exception ignored) {}
        }
        if (chosenDeck != null) {
            if (chosenDeck.aspects() != null) side.deckAspects.addAll(chosenDeck.aspects());
            for (Map.Entry<String, Integer> entry : chosenDeck.cards().entrySet()) {
                try {
                    CardDefinition def = registry.get(entry.getKey());
                    registerDeckMeta(side, def);
                    if (coverImg == null && def instanceof ChampionDefinition && def.getImage() != null) {
                        coverImg = def.getImage();
                    }
                    for (int i = 0; i < entry.getValue(); i++) side.deck.add(def);
                } catch (NoSuchElementException ignored) {}
            }
        }
        if (coverImg == null) {
            try { coverImg = registry.get("barad_dur").getImage(); } catch (Exception ignored) {}
        }
        side.portraitImage = coverImg;
        Collections.shuffle(side.deck, rng);
    }

    private void buildBotDeck(SideState bot, boolean redBlackTheme) {
        Set<Aspect> allowed = redBlackTheme ? Set.of(Aspect.RED, Aspect.BLACK) : Set.of(Aspect.BLUE, Aspect.WHITE);
        bot.deckAspects.addAll(allowed);

        List<CardDefinition> pool = registry.getCollectible().stream()
                .filter(c -> c.getAspects() != null && allowed.containsAll(c.getAspects()))
                .toList();
        if (pool.isEmpty()) {
            pool = registry.getCollectible();
        }

        for (CardDefinition def : pool) {
            int copies = (def instanceof ChampionDefinition) ? 2 : 3;
            registerDeckMeta(bot, def);
            for (int i = 0; i < copies && bot.deck.size() < 45; i++) {
                bot.deck.add(def);
            }
        }
        try {
            bot.portraitImage = registry.get(redBlackTheme ? "barad_dur" : "aragorn").getImage();
        } catch (Exception ignored) {}
        Collections.shuffle(bot.deck, rng);
    }

    private static void registerDeckMeta(SideState side, CardDefinition def) {
        if (def.getAspects() != null) side.deckAspects.addAll(def.getAspects());
        if (def instanceof ChampionDefinition champ && champ.getLevelUp() != null) {
            boolean already = side.deckChampions.stream().anyMatch(c -> c.getId().equals(champ.getId()));
            if (!already) side.deckChampions.add(champ);
        }
    }

    private void drawInitialHand(SideState side, int count) {
        for (int i = 0; i < count && !side.deck.isEmpty(); i++) {
            side.hand.add(side.deck.removeFirst());
        }
    }

    private static Difficulty parseDifficulty(String name) {
        if (name == null) return Difficulty.MEDIUM;
        String lower = name.toLowerCase();
        if (lower.contains("easy")) return Difficulty.EASY;
        if (lower.contains("hard")) return Difficulty.HARD;
        return Difficulty.MEDIUM;
    }

    // -------------------------------------------------------------------------
    // Player Actions (TabletopPanel.MatchActionListener)
    // -------------------------------------------------------------------------
    @Override
    public void onPlayCard(int handIndex, CardDefinition card, TabletopPanel.TargetSelection target) {
        if (winner != null || !self.username.equals(actingPlayer)) return;
        if (handIndex < 0 || handIndex >= self.hand.size()) return;
        if (card.getCost() > self.curResources) {
            logEntries.add("[INFO] Not enough resources for " + card.getName()
                    + " (costs " + card.getCost() + ", have " + self.curResources + ").");
            emitUpdate();
            return;
        }

        self.hand.remove(handIndex);
        self.curResources -= card.getCost();
        resolvePlayedCard(self, card, target);
        checkLevelUps(null);
        checkMatchOver();
        emitUpdate();
    }

    @Override
    public void onAttack(int attackerInstanceId, TabletopPanel.TargetSelection target) {
        if (winner != null || !self.username.equals(actingPlayer) || target == null) return;
        LivePermanent attacker = findUnitInSide(self, attackerInstanceId);
        if (attacker == null || !canUnitAttack(self, attacker)) {
            logEntries.add("[INFO] That unit cannot attack right now.");
            emitUpdate();
            return;
        }

        SideState defenderSide = findSideByName(target.ownerUsername());
        if (defenderSide == null || defenderSide == self || defenderSide.hp <= 0) return;

        if (target.kind() == TabletopPanel.TargetSelection.TargetKind.PLAYER) {
            if (hasBlockingGuard(self, attacker, defenderSide)) {
                logEntries.add("[INFO] A Guard unit is blocking! Attack the Guard unit first.");
                emitUpdate();
                return;
            }
            resolveCombat(self, attacker, defenderSide, null);
        } else if (target.instanceId() != null) {
            LivePermanent defUnit = findUnitInSide(defenderSide, target.instanceId());
            if (defUnit == null) return;
            if (!canEngage(self, attacker, defenderSide, defUnit)) {
                logEntries.add("[INFO] Cannot target Flying unit without Flying or Reach.");
                emitUpdate();
                return;
            }
            if (hasBlockingGuard(self, attacker, defenderSide) && !blocksAsGuard(self, attacker, defenderSide, defUnit)) {
                logEntries.add("[INFO] A Guard unit is blocking! You must attack a Guard unit first.");
                emitUpdate();
                return;
            }
            resolveCombat(self, attacker, defenderSide, defUnit);
        }

        sweepDeadUnits();
        checkLevelUps(null);
        checkMatchOver();
        emitUpdate();
    }

    @Override
    public void onUseAbility(int sourceInstanceId) {
        if (winner != null || !self.username.equals(actingPlayer)) return;
        LivePermanent perm = findPermanentInSide(self, sourceInstanceId);
        if (perm == null || perm.exhausted) return;

        List<CardSpecs.ActivatedAbilitySpec> abilities = (perm.card instanceof UnitDefinition u)
                ? u.getActivatedAbilities()
                : (perm.card instanceof ArtifactDefinition a ? a.getActivatedAbility() : List.of());
        if (abilities == null || abilities.isEmpty()) return;

        CardSpecs.ActivatedAbilitySpec spec = abilities.getFirst();
        int cost = (spec.cost() != null) ? spec.cost().resources() : 0;
        if (cost > self.curResources) {
            logEntries.add("[INFO] Not enough resources to activate " + perm.card.getName() + " (needs " + cost + ").");
            emitUpdate();
            return;
        }
        self.curResources -= cost;
        if (spec.cost() != null && spec.cost().exhaust()) perm.exhausted = true;

        EffectSpec eff = spec.execute();
        if (eff != null && "HEAL".equals(eff.api())) {
            LivePermanent wounded = self.units.stream()
                    .filter(u -> u.damageTaken > 0)
                    .max(Comparator.comparingInt(u -> u.damageTaken))
                    .orElse(self.units.isEmpty() ? null : self.units.getFirst());
            if (wounded != null) {
                wounded.damageTaken = Math.max(0, wounded.damageTaken - eff.amount());
                logEntries.add("[R" + roundNumber + "] " + perm.card.getName() + " healed "
                        + wounded.card.getName() + " for " + eff.amount() + ".");
            }
        } else if (eff != null && "BUFF".equals(eff.api())) {
            LivePermanent target = self.units.isEmpty() ? null : self.units.getFirst();
            if (target != null) {
                if ("HEALTH".equalsIgnoreCase(eff.stat())) target.roundHealthBonus += eff.amount();
                if ("POWER".equalsIgnoreCase(eff.stat())) target.roundPowerBonus += eff.amount();
                logEntries.add("[R" + roundNumber + "] " + perm.card.getName() + " buffed "
                        + target.card.getName() + " (+" + ("POWER".equalsIgnoreCase(eff.stat()) ? eff.amount() + "|+0" : "0|+" + eff.amount()) + ").");
            }
        }
        emitUpdate();
    }

    @Override
    public void onPass() {
        if (winner != null || !self.username.equals(actingPlayer)) return;
        logEntries.add("[R" + roundNumber + "] " + self.username + " passed.");
        beginBotTurns();
    }

    @Override
    public void onTakeInitiative() {
        if (winner != null || !self.username.equals(actingPlayer)) return;
        initiativeHolder = self.username;
        logEntries.add("[R" + roundNumber + "] " + self.username + " claimed Initiative!");
        beginBotTurns();
    }

    @Override
    public void onSendChat(String message) {
        logEntries.add(self.username + ": " + message);
        emitUpdate();
    }

    @Override
    public void onLeaveMatch() {
        matchClosed = true;
        if (botStepTimer != null && botStepTimer.isRunning()) {
            botStepTimer.stop();
        }
        if (onLeave != null) onLeave.run();
    }

    // -------------------------------------------------------------------------
    // AI Bot Turn Execution (Stepped 550ms Timer so animations play cleanly!)
    // -------------------------------------------------------------------------
    private void beginBotTurns() {
        if (winner != null || matchClosed) return;
        currentBotIdx = 0;
        advanceToNextLivingBot();
    }

    private void advanceToNextLivingBot() {
        while (currentBotIdx < opponents.size() && opponents.get(currentBotIdx).hp <= 0) {
            currentBotIdx++;
        }
        if (currentBotIdx >= opponents.size()) {
            runRegroupAndNextRound();
            return;
        }
        SideState bot = opponents.get(currentBotIdx);
        actingPlayer = bot.username;
        botActionsRemaining = switch (bot.difficulty) {
            case EASY -> 2;
            case MEDIUM -> 4;
            case HARD -> 6;
        };
        emitUpdate();
        scheduleNextBotStep();
    }

    private void scheduleNextBotStep() {
        if (matchClosed || winner != null) return;
        if (botStepTimer != null && botStepTimer.isRunning()) botStepTimer.stop();
        botStepTimer = new javax.swing.Timer(550, e -> executeOneBotStep());
        botStepTimer.setRepeats(false);
        botStepTimer.start();
    }

    private void executeOneBotStep() {
        if (matchClosed || winner != null) return;
        if (currentBotIdx >= opponents.size()) {
            runRegroupAndNextRound();
            return;
        }

        SideState bot = opponents.get(currentBotIdx);
        boolean acted = false;
        if (botActionsRemaining > 0 && bot.hp > 0) {
            botActionsRemaining--;
            acted = performBestBotAction(bot);
        }

        sweepDeadUnits();
        checkLevelUps(null);
        checkMatchOver();
        emitUpdate();

        if (winner != null) return;

        if (acted && botActionsRemaining > 0) {
            scheduleNextBotStep();
        } else {
            logEntries.add("[R" + roundNumber + "] " + bot.username + " passed.");
            currentBotIdx++;
            advanceToNextLivingBot();
        }
    }

    private boolean performBestBotAction(SideState bot) {
        // 1. Try playing a playable card from hand (Easy sometimes stops after 1 card)
        CardDefinition bestCard = chooseBotCardToPlay(bot);
        if (bestCard != null && (bot.difficulty != Difficulty.EASY || rng.nextDouble() < 0.72)) {
            TabletopPanel.TargetSelection target = chooseBotCardTarget(bot, bestCard);
            if (!needsTarget(bestCard) || target != null) {
                bot.hand.remove(bestCard);
                bot.curResources -= bestCard.getCost();
                resolvePlayedCard(bot, bestCard, target);
                return true;
            }
        }

        // 2. Try attacking with a ready unit
        LivePermanent attacker = bot.units.stream()
                .filter(u -> canUnitAttack(bot, u))
                .max(Comparator.comparingInt(u -> getEffectivePower(bot, u)))
                .orElse(null);

        if (attacker != null) {
            SideState targetSide = self; // focus the human player (or living opponent)
            if (targetSide.hp > 0) {
                LivePermanent targetUnit = chooseBotAttackUnitTarget(bot, attacker, targetSide);
                if (targetUnit != null) {
                    resolveCombat(bot, attacker, targetSide, targetUnit);
                    return true;
                }
                if (!hasBlockingGuard(bot, attacker, targetSide)) {
                    resolveCombat(bot, attacker, targetSide, null);
                    return true;
                }
            }
        }
        return false;
    }

    private CardDefinition chooseBotCardToPlay(SideState bot) {
        List<CardDefinition> affordable = new ArrayList<>();
        for (CardDefinition c : bot.hand) {
            if (c.getCost() > bot.curResources) continue;
            if (needsTarget(c) && chooseBotCardTarget(bot, c) == null) continue;
            affordable.add(c);
        }
        if (affordable.isEmpty()) return null;
        if (bot.difficulty == Difficulty.EASY) {
            return affordable.get(rng.nextInt(affordable.size()));
        }
        // Medium & Hard: prefer highest-cost curve play; Hard prioritizes removal when behind on board
        affordable.sort((a, b) -> Integer.compare(scoreBotCard(bot, b), scoreBotCard(bot, a)));
        return affordable.getFirst();
    }

    private int scoreBotCard(SideState bot, CardDefinition c) {
        int score = c.getCost() * 10;
        if (c instanceof ChampionDefinition) score += 18;
        if (c instanceof UnitDefinition) score += 12;
        if (c instanceof UpgradeDefinition && !bot.units.isEmpty()) score += 10;
        if (bot.difficulty == Difficulty.HARD && c instanceof EventDefinition && !self.units.isEmpty()) {
            score += 15;
        }
        return score;
    }

    private TabletopPanel.TargetSelection chooseBotCardTarget(SideState bot, CardDefinition card) {
        if (card instanceof UpgradeDefinition) {
            LivePermanent best = bot.units.stream()
                    .max(Comparator.comparingInt(u -> getEffectivePower(bot, u) + getEffectiveHealth(bot, u)))
                    .orElse(null);
            return best == null ? null : new TabletopPanel.TargetSelection(
                    TabletopPanel.TargetSelection.TargetKind.UNIT, bot.username, best.instanceId,
                    best.card.getName() + " (" + bot.username + ")");
        }
        if (card instanceof EventDefinition ev && ev.getEffects() != null && !ev.getEffects().isEmpty()) {
            EffectSpec eff = ev.getEffects().getFirst();
            String api = eff.api();
            if ("DEAL_DAMAGE".equals(api) || "DESTROY".equals(api) || "EXILE".equals(api) || "TAP".equals(api)) {
                LivePermanent threat = self.units.stream()
                        .max(Comparator.comparingInt(u -> getEffectivePower(self, u) * 2 + getEffectiveHealth(self, u)))
                        .orElse(null);
                if (threat != null) {
                    return new TabletopPanel.TargetSelection(
                            TabletopPanel.TargetSelection.TargetKind.UNIT, self.username, threat.instanceId,
                            threat.card.getName() + " (" + self.username + ")");
                }
                if ("UNIT_OR_PLAYER".equals(eff.validTarget())) {
                    return new TabletopPanel.TargetSelection(
                            TabletopPanel.TargetSelection.TargetKind.PLAYER, self.username, null, self.username);
                }
                return null;
            }
            if ("BUFF".equals(api) || "HEAL".equals(api)) {
                LivePermanent ally = bot.units.stream()
                        .max(Comparator.comparingInt(u -> getEffectivePower(bot, u)))
                        .orElse(null);
                return ally == null ? null : new TabletopPanel.TargetSelection(
                        TabletopPanel.TargetSelection.TargetKind.UNIT, bot.username, ally.instanceId,
                        ally.card.getName() + " (" + bot.username + ")");
            }
        }
        return null;
    }

    private LivePermanent chooseBotAttackUnitTarget(SideState bot, LivePermanent attacker, SideState defender) {
        List<LivePermanent> guards = defender.units.stream()
                .filter(u -> blocksAsGuard(bot, attacker, defender, u))
                .toList();
        if (!guards.isEmpty()) {
            // Must attack a Guard — pick one we can kill, or lowest HP
            return guards.stream()
                    .min(Comparator.comparingInt(u -> getEffectiveHealth(defender, u)))
                    .orElse(guards.getFirst());
        }
        // No Guard blocking: Hard/Medium look for favorable trades, otherwise go face!
        if (bot.difficulty == Difficulty.EASY) {
            return null;
        }
        int atkPow = getEffectivePower(bot, attacker);
        int atkHp = getEffectiveHealth(bot, attacker);
        boolean hasFS = hasKeyword(bot, attacker, Keywords.FIRST_STRIKE) || hasKeyword(bot, attacker, Keywords.DOUBLE_STRIKE);
        for (LivePermanent enemy : defender.units) {
            if (!canEngage(bot, attacker, defender, enemy)) continue;
            int enemyPow = getEffectivePower(defender, enemy);
            int enemyHp = getEffectiveHealth(defender, enemy);
            boolean canKill = atkPow >= enemyHp || hasKeyword(bot, attacker, Keywords.DEATHTOUCH);
            boolean survives = (hasFS && canKill) || enemyPow < atkHp;
            if (canKill && survives && enemyPow >= 3) {
                return enemy;
            }
        }
        return null; // go face!
    }

    private static boolean needsTarget(CardDefinition card) {
        if (card instanceof UpgradeDefinition) return true;
        if (card instanceof EventDefinition ev) {
            return ev.getTargetFilter() != null && !ev.getTargetFilter().isBlank();
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Round Regroup, Triggers & Level-Ups
    // -------------------------------------------------------------------------
    private void runRegroupAndNextRound() {
        if (winner != null || matchClosed) return;

        // 1. Round End triggers & expire END_OF_ROUND buffs
        firePhaseTriggers("ROUND_END");
        sweepDeadUnits();
        checkLevelUps("ROUND_END");
        for (SideState side : allSides()) {
            for (LivePermanent u : side.units) {
                u.roundPowerBonus = 0;
                u.roundHealthBonus = 0;
            }
        }
        sweepDeadUnits();
        if (checkMatchOver()) {
            emitUpdate();
            return;
        }

        // 2. Advance round, untap, clear summoning sickness, gain +1 resource, draw 1 card
        roundNumber++;
        for (SideState side : allSides()) {
            if (side.hp <= 0) continue;
            side.totalResources = Math.min(MAX_RESOURCES, side.totalResources + 1);
            side.curResources = side.totalResources;
            for (LivePermanent u : side.units) {
                u.exhausted = false;
                u.enteredThisTurn = false;
            }
            for (LivePermanent a : side.artifacts) {
                a.exhausted = false;
            }
            if (!side.deck.isEmpty()) {
                CardDefinition drawn = side.deck.removeFirst();
                side.hand.add(drawn);
                if (side == self) {
                    logEntries.add("[R" + roundNumber + "] Regroup: Resources " + side.curResources + "/" + side.totalResources
                            + ", drew " + drawn.getName() + ".");
                }
            } else {
                side.hp = 0;
                logEntries.add("[R" + roundNumber + "] " + side.username + " ran out of cards!");
            }
        }

        // 3. Round Start triggers & Round Start Champion Level-Ups (e.g. Aragorn 4+ allies!)
        firePhaseTriggers("ROUND_START");
        sweepDeadUnits();
        checkLevelUps("ROUND_START");
        checkMatchOver();

        actingPlayer = self.username;
        emitUpdate();
    }

    private void firePhaseTriggers(String phaseName) {
        for (SideState side : allSides()) {
            if (side.hp <= 0) continue;
            List<LivePermanent> perms = new ArrayList<>();
            perms.addAll(side.artifacts);
            perms.addAll(side.units);
            for (LivePermanent perm : perms) {
                List<TriggerSpec> triggers = (perm.card instanceof UnitDefinition u)
                        ? u.getTriggers()
                        : (perm.card instanceof ArtifactDefinition a ? a.getTriggers() : List.of());
                if (triggers == null) continue;
                for (TriggerSpec tr : triggers) {
                    if ("PHASE".equals(tr.mode()) && phaseName.equals(tr.phase()) && tr.execute() != null) {
                        resolveSimpleTriggerEffect(side, perm, tr.execute());
                    }
                }
            }
        }
    }

    private void resolveSimpleTriggerEffect(SideState owner, LivePermanent source, EffectSpec eff) {
        if (eff == null) return;
        switch (eff.api()) {
            case "DEAL_DAMAGE" -> {
                if ("ALL_OPPONENTS".equals(eff.defined())) {
                    for (SideState other : allSides()) {
                        if (other != owner && other.hp > 0) {
                            other.hp = Math.max(0, other.hp - eff.amount());
                        }
                    }
                    logEntries.add("[R" + roundNumber + "] " + source.card.getName()
                            + " dealt " + eff.amount() + " damage to opposing player(s).");
                }
            }
            case "CREATE" -> {
                if (eff.tokenId() != null && eff.amount() > 0) {
                    try {
                        CardDefinition token = registry.get(eff.tokenId());
                        for (int i = 0; i < eff.amount(); i++) {
                            LivePermanent spawned = new LivePermanent(nextInstanceId.getAndIncrement(), token);
                            if (token instanceof UnitDefinition) {
                                spawned.exhausted = !hasKeyword(owner, spawned, Keywords.HASTE);
                                owner.units.add(spawned);
                                owner.alliesPlayedCount++;
                            } else {
                                owner.artifacts.add(spawned);
                            }
                        }
                        logEntries.add("[R" + roundNumber + "] " + source.card.getName()
                                + " created " + eff.amount() + " " + token.getName() + ".");
                    } catch (Exception ignored) {}
                }
            }
            case "HEAL" -> {
                if ("SELF".equals(eff.defined()) && source.isUnit()) {
                    source.damageTaken = Math.max(0, source.damageTaken - eff.amount());
                } else if ("YOU".equals(eff.defined())) {
                    healPlayer(owner, eff.amount());
                }
            }
            case "SACRIFICE" -> {
                // Barad-Dur Round End: sacrifice another friendly unit -> heal self & player for 3
                LivePermanent sac = owner.units.stream()
                        .filter(u -> u != source)
                        .min(Comparator.comparingInt(u -> getEffectivePower(owner, u) + getEffectiveHealth(owner, u)))
                        .orElse(null);
                if (sac != null) {
                    owner.units.remove(sac);
                    owner.discard.add(sac.card);
                    globalUnitsDied++;
                    logEntries.add("[R" + roundNumber + "] " + source.card.getName()
                            + " sacrificed " + sac.card.getName() + ".");
                    if (eff.onSuccess() != null) {
                        resolveSimpleTriggerEffect(owner, source, eff.onSuccess());
                    }
                }
            }
            default -> {}
        }
        if (eff.subAbility() != null) {
            resolveSimpleTriggerEffect(owner, source, eff.subAbility());
        }
    }

    // -------------------------------------------------------------------------
    // Card Resolution & Combat
    // -------------------------------------------------------------------------
    private void resolvePlayedCard(SideState owner, CardDefinition card, TabletopPanel.TargetSelection target) {
        if (card instanceof ArtifactDefinition) {
            owner.artifacts.add(new LivePermanent(nextInstanceId.getAndIncrement(), card));
            logEntries.add("[R" + roundNumber + "] " + owner.username + " deployed " + card.getName() + ".");
        } else if (card instanceof UnitDefinition unit) {
            LivePermanent spawned = new LivePermanent(nextInstanceId.getAndIncrement(), card);
            spawned.exhausted = !hasKeyword(owner, spawned, Keywords.HASTE);
            owner.units.add(spawned);
            owner.alliesPlayedCount++;
            logEntries.add("[R" + roundNumber + "] " + owner.username + " played " + card.getName() + ".");
            if (unit.getTriggers() != null) {
                for (TriggerSpec tr : unit.getTriggers()) {
                    if ("CHANGES_ZONE".equals(tr.mode()) && tr.destination() == Zone.BOARD && tr.execute() != null) {
                        resolveSimpleTriggerEffect(owner, spawned, tr.execute());
                    }
                }
            }
        } else if (card instanceof UpgradeDefinition upgrade) {
            applyUpgrade(owner, upgrade, target);
        } else if (card instanceof EventDefinition event) {
            owner.discard.add(card);
            applyEvent(owner, event, target);
        }
    }

    private void applyUpgrade(SideState owner, UpgradeDefinition upgrade, TabletopPanel.TargetSelection target) {
        if (target == null || target.instanceId() == null) return;
        LivePermanent host = findUnitAnywhere(target.instanceId());
        if (host == null) return;
        if (upgrade.getModifiers() != null) {
            for (ModifierSpec m : upgrade.getModifiers()) {
                if ("POWER".equalsIgnoreCase(m.stat())) host.permPowerBonus += m.value();
                if ("HEALTH".equalsIgnoreCase(m.stat())) host.permHealthBonus += m.value();
            }
        }
        if (upgrade.getGrantedKeywords() != null) {
            host.extraKeywords.addAll(upgrade.getGrantedKeywords());
        }
        host.attachedUpgradeIds.add(upgrade.getId());
        logEntries.add("[R" + roundNumber + "] " + owner.username + " equipped " + upgrade.getName()
                + " onto " + host.card.getName() + ".");
    }

    private void applyEvent(SideState owner, EventDefinition event, TabletopPanel.TargetSelection target) {
        logEntries.add("[R" + roundNumber + "] " + owner.username + " cast " + event.getName()
                + (target != null ? " on " + target.displayName() : "") + ".");
        if (event.getEffects() == null) return;
        for (EffectSpec eff : event.getEffects()) {
            applyEventEffect(owner, eff, target);
        }
    }

    private void applyEventEffect(SideState owner, EffectSpec eff, TabletopPanel.TargetSelection target) {
        if (eff == null) return;
        switch (eff.api()) {
            case "DEAL_DAMAGE" -> {
                if (target != null && target.kind() == TabletopPanel.TargetSelection.TargetKind.PLAYER) {
                    SideState p = findSideByName(target.ownerUsername());
                    if (p != null) p.hp = Math.max(0, p.hp - eff.amount());
                } else if (target != null && target.instanceId() != null) {
                    LivePermanent u = findUnitAnywhere(target.instanceId());
                    if (u != null) u.damageTaken += eff.amount();
                }
            }
            case "HEAL" -> {
                if ("YOU".equals(eff.defined())) {
                    healPlayer(owner, eff.amount());
                } else if (target != null && target.instanceId() != null) {
                    LivePermanent u = findUnitAnywhere(target.instanceId());
                    if (u != null) u.damageTaken = Math.max(0, u.damageTaken - eff.amount());
                }
            }
            case "BUFF" -> {
                if (target != null && target.instanceId() != null) {
                    LivePermanent u = findUnitAnywhere(target.instanceId());
                    if (u != null) {
                        boolean roundDur = (eff.duration() == Duration.END_OF_ROUND || eff.duration() == Duration.END_OF_TURN);
                        if ("POWER".equalsIgnoreCase(eff.stat())) {
                            if (roundDur) u.roundPowerBonus += eff.amount(); else u.permPowerBonus += eff.amount();
                        } else if ("HEALTH".equalsIgnoreCase(eff.stat())) {
                            if (roundDur) u.roundHealthBonus += eff.amount(); else u.permHealthBonus += eff.amount();
                        } else if (eff.stat() != null && Keywords.isValid(eff.stat())) {
                            u.extraKeywords.add(Keywords.normalize(eff.stat()));
                        }
                    }
                }
            }
            case "TAP" -> {
                if (target != null && target.instanceId() != null) {
                    LivePermanent u = findUnitAnywhere(target.instanceId());
                    if (u != null) u.exhausted = true;
                }
            }
            case "DESTROY" -> {
                if (target != null && target.instanceId() != null) {
                    removePermanentAnywhere(target.instanceId(), false);
                }
            }
            case "EXILE" -> {
                if (target != null && target.instanceId() != null) {
                    removePermanentAnywhere(target.instanceId(), true);
                }
            }
            default -> {}
        }
        if (eff.subAbility() != null) {
            applyEventEffect(owner, eff.subAbility(), target);
        }
    }

    private void resolveCombat(SideState atkSide, LivePermanent attacker, SideState defSide, LivePermanent defender) {
        attacker.exhausted = true;
        int atkPow = getEffectivePower(atkSide, attacker);
        boolean atkLifelink = hasKeyword(atkSide, attacker, Keywords.LIFELINK);
        boolean atkDeathtouch = hasKeyword(atkSide, attacker, Keywords.DEATHTOUCH);
        boolean atkTrample = hasKeyword(atkSide, attacker, Keywords.TRAMPLE);
        boolean atkFS = hasKeyword(atkSide, attacker, Keywords.FIRST_STRIKE) || hasKeyword(atkSide, attacker, Keywords.DOUBLE_STRIKE);
        boolean atkDS = hasKeyword(atkSide, attacker, Keywords.DOUBLE_STRIKE);

        if (defender == null) {
            int hits = atkDS ? 2 : 1;
            int totalDmg = atkPow * hits;
            defSide.hp = Math.max(0, defSide.hp - totalDmg);
            int healed = atkLifelink ? healPlayer(atkSide, totalDmg) : 0;
            fireAttackEvent(new AttackEventSnapshot(
                    attacker.instanceId, atkSide.username, null, defSide.username, totalDmg, 0));
            logEntries.add("[R" + roundNumber + "] " + attacker.card.getName() + " hit " + defSide.username
                    + " for " + totalDmg + " damage" + (healed > 0 ? " (Lifelink +" + healed + ")" : "") + ".");
        } else {
            boolean defFS = hasKeyword(defSide, defender, Keywords.FIRST_STRIKE) || hasKeyword(defSide, defender, Keywords.DOUBLE_STRIKE);
            boolean defDS = hasKeyword(defSide, defender, Keywords.DOUBLE_STRIKE);
            boolean runFS = atkFS || defFS;

            int totalToDef = 0;
            int totalTrample = 0;
            int totalToAtk = 0;

            for (int step = 0; step < (runFS ? 2 : 1); step++) {
                boolean isFirstStep = runFS && step == 0;
                boolean atkHits = !isUnitDead(atkSide, attacker) && atkPow > 0
                        && (isFirstStep ? atkFS : (!atkFS || atkDS));
                boolean defHits = !isUnitDead(defSide, defender) && getEffectivePower(defSide, defender) > 0
                        && (isFirstStep ? defFS : (!defFS || defDS));

                if (atkHits) {
                    int defCurHp = getEffectiveHealth(defSide, defender);
                    int dmgUnit = atkPow;
                    int trample = 0;
                    if (atkTrample) {
                        int lethal = isUnitDead(defSide, defender) ? 0 : (atkDeathtouch ? Math.min(1, defCurHp) : Math.max(0, defCurHp));
                        dmgUnit = Math.min(atkPow, lethal);
                        trample = atkPow - dmgUnit;
                    }
                    if (dmgUnit > 0) {
                        defender.damageTaken += dmgUnit;
                        if (atkDeathtouch) defender.tookDeathtouch = true;
                        totalToDef += dmgUnit;
                    }
                    if (trample > 0) {
                        defSide.hp = Math.max(0, defSide.hp - trample);
                        totalTrample += trample;
                    }
                    if (atkLifelink) healPlayer(atkSide, dmgUnit + trample);
                }

                if (defHits) {
                    int defPow = getEffectivePower(defSide, defender);
                    attacker.damageTaken += defPow;
                    if (hasKeyword(defSide, defender, Keywords.DEATHTOUCH)) attacker.tookDeathtouch = true;
                    totalToAtk += defPow;
                    if (hasKeyword(defSide, defender, Keywords.LIFELINK)) healPlayer(defSide, defPow);
                }
            }

            fireAttackEvent(new AttackEventSnapshot(
                    attacker.instanceId, atkSide.username, defender.instanceId, defSide.username,
                    totalToDef + totalTrample, totalToAtk));
            logEntries.add("[R" + roundNumber + "] " + attacker.card.getName() + " fought " + defender.card.getName()
                    + " (dealt " + totalToDef + (totalTrample > 0 ? " + " + totalTrample + " trample" : "")
                    + ", took " + totalToAtk + ").");
        }

        // Advance ATTACK-based champion progress if attacker survived
        if (!isUnitDead(atkSide, attacker) && attacker.card instanceof ChampionDefinition c
                && !attacker.leveled && c.getLevelUp() != null && "ATTACK".equals(c.getLevelUp().mode())) {
            attacker.boardProgress++;
        }
    }

    private void fireAttackEvent(AttackEventSnapshot atk) {
        if (onAttackEvent == null || atk == null) return;
        if (SwingUtilities.isEventDispatchThread()) {
            onAttackEvent.accept(atk);
        } else {
            SwingUtilities.invokeLater(() -> onAttackEvent.accept(atk));
        }
    }

    private void sweepDeadUnits() {
        for (SideState side : allSides()) {
            Iterator<LivePermanent> it = side.units.iterator();
            while (it.hasNext()) {
                LivePermanent u = it.next();
                if (isUnitDead(side, u)) {
                    it.remove();
                    side.discard.add(u.card);
                    globalUnitsDied++;
                    logEntries.add("[DEATH] " + side.username + "'s " + u.card.getName() + " died.");
                    // Fire death triggers (e.g. Ash Cultist)
                    if (u.card instanceof UnitDefinition ud && ud.getTriggers() != null) {
                        for (TriggerSpec tr : ud.getTriggers()) {
                            if ("CHANGES_ZONE".equals(tr.mode()) && tr.origin() == Zone.BOARD
                                    && tr.destination() == Zone.DISCARD && tr.execute() != null) {
                                resolveSimpleTriggerEffect(side, u, tr.execute());
                            }
                        }
                    }
                }
            }
        }
    }

    private void checkLevelUps(String currentPhase) {
        for (SideState side : allSides()) {
            for (LivePermanent u : side.units) {
                if (!(u.card instanceof ChampionDefinition champ) || u.leveled || champ.getLevelUp() == null) continue;
                LevelUpSpec spec = champ.getLevelUp();
                if (spec.levelUpPhase() != null && !spec.levelUpPhase().isBlank()) {
                    if (currentPhase == null || !spec.levelUpPhase().equalsIgnoreCase(currentPhase)) continue;
                }
                int prog = computeChampionProgress(side, champ, u);
                if (prog >= spec.threshold() && spec.leveledFormId() != null) {
                    try {
                        ChampionDefinition lvl2 = (ChampionDefinition) registry.get(spec.leveledFormId());
                        u.card = lvl2;
                        u.leveled = true;
                        logEntries.add("[LEVEL UP] " + side.username + "'s " + champ.getName()
                                + " leveled up into " + lvl2.getName() + "!");
                    } catch (Exception ignored) {}
                }
            }
        }
    }

    private int computeChampionProgress(SideState side, ChampionDefinition base, LivePermanent boardInst) {
        LevelUpSpec spec = base.getLevelUp();
        if (spec == null) return 0;
        if ("BOARD_COUNT".equals(spec.mode())) {
            return side.units.size();
        }
        if ("ATTACK".equals(spec.mode())) {
            return boardInst != null ? boardInst.boardProgress : 0;
        }
        if ("CHANGES_ZONE".equals(spec.mode()) && spec.destination() == Zone.BOARD) {
            return side.alliesPlayedCount;
        }
        return globalUnitsDied;
    }

    private boolean checkMatchOver() {
        if (winner != null) return true;
        boolean anyOppAlive = opponents.stream().anyMatch(o -> o.hp > 0);
        if (self.hp <= 0 && !anyOppAlive) {
            phase = "END";
            winner = "DRAW";
        } else if (self.hp <= 0) {
            phase = "END";
            winner = opponents.stream().filter(o -> o.hp > 0).map(o -> o.username).findFirst().orElse("Bot");
        } else if (!opponents.isEmpty() && !anyOppAlive) {
            phase = "END";
            winner = self.username;
        }

        if (winner != null && !resultRecorded) {
            resultRecorded = true;
            if (botStepTimer != null && botStepTimer.isRunning()) botStepTimer.stop();
            // Save bot match win/loss to Neon on a background thread (without inflating PvP ELO)
            List<String> names = new ArrayList<>();
            names.add(self.username);
            for (SideState o : opponents) names.add(o.username);
            final String finalWinner = winner;
            final int finalRound = roundNumber;
            new Thread(() -> MatchResultRecorder.recordFinishedMatch(names, finalWinner, finalRound, false),
                    "bot-stats-saver").start();
        }
        return winner != null;
    }

    // -------------------------------------------------------------------------
    // Effective Stats, Auras & Keyword Legality Helpers
    // -------------------------------------------------------------------------
    private int getEffectivePower(SideState owner, LivePermanent u) {
        if (!(u.card instanceof UnitDefinition def)) return 0;
        int total = def.getPower() + u.permPowerBonus + u.roundPowerBonus;
        for (LivePermanent src : allBoardPermanents(owner)) {
            for (CardSpecs.AuraSpec aura : extractAuras(src.card)) {
                if (auraAppliesTo(aura, src, u)) total += aura.powerBonus();
            }
        }
        return Math.max(0, total);
    }

    private int getEffectiveMaxHealth(SideState owner, LivePermanent u) {
        if (!(u.card instanceof UnitDefinition def)) return 0;
        int total = def.getHealth() + u.permHealthBonus + u.roundHealthBonus;
        for (LivePermanent src : allBoardPermanents(owner)) {
            for (CardSpecs.AuraSpec aura : extractAuras(src.card)) {
                if (auraAppliesTo(aura, src, u)) total += aura.healthBonus();
            }
        }
        return total;
    }

    private int getEffectiveHealth(SideState owner, LivePermanent u) {
        return getEffectiveMaxHealth(owner, u) - u.damageTaken;
    }

    private boolean isUnitDead(SideState owner, LivePermanent u) {
        return u.tookDeathtouch || getEffectiveHealth(owner, u) <= 0;
    }

    private Set<String> getEffectiveKeywords(SideState owner, LivePermanent u) {
        Set<String> kws = new LinkedHashSet<>();
        if (u.card instanceof UnitDefinition def && def.getKeywords() != null) {
            kws.addAll(def.getKeywords());
        }
        kws.addAll(u.extraKeywords);
        for (LivePermanent src : allBoardPermanents(owner)) {
            for (CardSpecs.AuraSpec aura : extractAuras(src.card)) {
                if (auraAppliesTo(aura, src, u) && aura.grantedKeywords() != null) {
                    kws.addAll(aura.grantedKeywords());
                }
            }
        }
        return kws;
    }

    private boolean hasKeyword(SideState owner, LivePermanent u, String kw) {
        return getEffectiveKeywords(owner, u).contains(Keywords.normalize(kw));
    }

    private boolean canUnitAttack(SideState owner, LivePermanent u) {
        return u.isUnit() && !u.exhausted && !isUnitDead(owner, u)
                && getEffectivePower(owner, u) > 0
                && (!u.enteredThisTurn || hasKeyword(owner, u, Keywords.HASTE));
    }

    private boolean canEngage(SideState atkSide, LivePermanent atk, SideState defSide, LivePermanent def) {
        if (hasKeyword(defSide, def, Keywords.FLYING)) {
            return hasKeyword(atkSide, atk, Keywords.FLYING) || hasKeyword(atkSide, atk, Keywords.REACH);
        }
        return true;
    }

    private boolean blocksAsGuard(SideState atkSide, LivePermanent atk, SideState defSide, LivePermanent def) {
        if (!hasKeyword(defSide, def, Keywords.GUARD) || !canEngage(atkSide, atk, defSide, def)) return false;
        if (hasKeyword(atkSide, atk, Keywords.FLYING)) {
            return hasKeyword(defSide, def, Keywords.FLYING) || hasKeyword(defSide, def, Keywords.REACH);
        }
        return true;
    }

    private boolean hasBlockingGuard(SideState atkSide, LivePermanent atk, SideState defSide) {
        if (hasKeyword(atkSide, atk, Keywords.SABOTEUR)) return false;
        return defSide.units.stream().anyMatch(u -> blocksAsGuard(atkSide, atk, defSide, u));
    }

    private static int healPlayer(SideState side, int amount) {
        if (amount <= 0 || side.hp >= MAX_PLAYER_HP) return 0;
        int before = side.hp;
        side.hp = Math.min(MAX_PLAYER_HP, side.hp + amount);
        return side.hp - before;
    }

    private static boolean auraAppliesTo(CardSpecs.AuraSpec aura, LivePermanent source, LivePermanent target) {
        if (aura == null || aura.affected() == null) return false;
        String f = aura.affected().toUpperCase();
        if (f.contains("OTHER") && source == target) return false;
        return f.startsWith("UNIT");
    }

    private static List<CardSpecs.AuraSpec> extractAuras(CardDefinition def) {
        if (def instanceof UnitDefinition u) return u.getAuras();
        if (def instanceof ArtifactDefinition a) return a.getAuras();
        return List.of();
    }

    private static List<LivePermanent> allBoardPermanents(SideState side) {
        List<LivePermanent> list = new ArrayList<>(side.units.size() + side.artifacts.size());
        list.addAll(side.units);
        list.addAll(side.artifacts);
        return list;
    }

    private List<SideState> allSides() {
        List<SideState> all = new ArrayList<>(1 + opponents.size());
        all.add(self);
        all.addAll(opponents);
        return all;
    }

    private SideState findSideByName(String name) {
        if (name == null) return null;
        if (self.username.equalsIgnoreCase(name)) return self;
        for (SideState o : opponents) {
            if (o.username.equalsIgnoreCase(name)) return o;
        }
        return null;
    }

    private LivePermanent findUnitInSide(SideState side, int id) {
        for (LivePermanent u : side.units) if (u.instanceId == id) return u;
        return null;
    }

    private LivePermanent findPermanentInSide(SideState side, int id) {
        for (LivePermanent u : side.units) if (u.instanceId == id) return u;
        for (LivePermanent a : side.artifacts) if (a.instanceId == id) return a;
        return null;
    }

    private LivePermanent findUnitAnywhere(int id) {
        for (SideState s : allSides()) {
            LivePermanent u = findUnitInSide(s, id);
            if (u != null) return u;
        }
        return null;
    }

    private void removePermanentAnywhere(int id, boolean exile) {
        for (SideState s : allSides()) {
            for (Iterator<LivePermanent> it = s.units.iterator(); it.hasNext(); ) {
                LivePermanent u = it.next();
                if (u.instanceId == id) {
                    it.remove();
                    if (exile) s.exile.add(u.card);
                    else { s.discard.add(u.card); globalUnitsDied++; }
                    return;
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Snapshot Builder for TabletopPanel
    // -------------------------------------------------------------------------
    private void emitUpdate() {
        PlayerBoardView selfView = toBoardView(self);
        List<PlayerBoardView> oppViews = new ArrayList<>();
        for (SideState opp : opponents) oppViews.add(toBoardView(opp));

        onUpdate.accept(new MatchView(
                roundNumber, phase, actingPlayer, initiativeHolder,
                selfView, oppViews, List.copyOf(self.hand), List.copyOf(logEntries), winner
        ));
    }

    private PlayerBoardView toBoardView(SideState side) {
        List<BoardCardView> artViews = new ArrayList<>();
        for (LivePermanent a : side.artifacts) {
            boolean usable = !a.exhausted && a.card instanceof ArtifactDefinition ad
                    && !ad.getActivatedAbility().isEmpty()
                    && (ad.getActivatedAbility().getFirst().cost() == null
                        || ad.getActivatedAbility().getFirst().cost().resources() <= side.curResources);
            artViews.add(new BoardCardView(
                    a.instanceId, a.card, null, null, null, null, a.exhausted,
                    Set.of(), false, usable, false, List.of()
            ));
        }

        List<BoardCardView> unitViews = new ArrayList<>();
        for (LivePermanent u : side.units) {
            int pow = getEffectivePower(side, u);
            int maxHp = getEffectiveMaxHealth(side, u);
            int hp = getEffectiveHealth(side, u);
            Set<String> extraKws = new LinkedHashSet<>(getEffectiveKeywords(side, u));
            if (u.card instanceof UnitDefinition def && def.getKeywords() != null) {
                extraKws.removeAll(def.getKeywords());
            }
            boolean usable = !u.exhausted && u.card instanceof UnitDefinition ud
                    && !ud.getActivatedAbilities().isEmpty()
                    && (ud.getActivatedAbilities().getFirst().cost() == null
                        || ud.getActivatedAbilities().getFirst().cost().resources() <= side.curResources);

            unitViews.add(new BoardCardView(
                    u.instanceId, u.card, pow, hp, maxHp, u.boardProgress, u.exhausted,
                    extraKws, canUnitAttack(side, u), usable, u.leveled, u.attachedUpgradeIds
            ));
        }

        List<PlayerBoardView.ChampionProgressView> champViews = new ArrayList<>();
        for (ChampionDefinition base : side.deckChampions) {
            LevelUpSpec spec = base.getLevelUp();
            int threshold = spec != null ? spec.threshold() : 0;
            String lvl2Id = spec != null ? spec.leveledFormId() : null;
            LivePermanent onBoard = side.units.stream()
                    .filter(u -> u.card.getId().equals(base.getId()) || (lvl2Id != null && u.card.getId().equals(lvl2Id)))
                    .findFirst().orElse(null);
            boolean leveled = onBoard != null && onBoard.leveled;
            int prog = Math.min(threshold, computeChampionProgress(side, base, onBoard));
            champViews.add(new PlayerBoardView.ChampionProgressView(
                    base.getId(), (leveled && lvl2Id != null) ? lvl2Id : base.getId(),
                    prog, threshold, leveled
            ));
        }

        return new PlayerBoardView(
                side.username, side.hp, MAX_PLAYER_HP, side.curResources, side.totalResources,
                side.hand.size(), side.deck.size(), side.discard.size(), side.hp <= 0,
                artViews, unitViews, side.discard, side.exile,
                side.portraitImage, side.deckName, side.isBot, side.deckAspects, champViews
        );
    }
}
