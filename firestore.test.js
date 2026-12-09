const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_trader_01";
const BOB_UID = "bob_trader_02";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write any desk collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/tradeLogs`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/positions`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/settings`).get());
});

test("Owner can create and update DeskConfig while cross-user and delete are denied", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  const configRef = aliceDb.collection(`users/${ALICE_UID}/settings`).doc("deskConfig");
  await assertSucceeds(
    configRef.set({
      userId: ALICE_UID,
      executionMode: "PAPER",
      paperCashUsdt: 10000.0,
      maxPositionPct: 20.0,
      maxRiskPerTradePct: 2.0,
      dailyLossLimitUsd: 500.0,
      maxOpenPositions: 4,
      watchedPairs: ["BTCUSDT", "ETHUSDT", "SOLUSDT"],
      deskDirective: "Monitor volume spikes with strict invalidation.",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Partial update succeeds
  await assertSucceeds(
    configRef.update({
      paperCashUsdt: 9200.0,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Shadow field rejected
  await assertFails(
    configRef.update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Cross-user access denied
  await assertFails(bobDb.collection(`users/${ALICE_UID}/settings`).doc("deskConfig").get());

  // Delete denied
  await assertFails(configRef.delete());
});

test("TradeLog is immutable after creation/closure and losing trades cannot be deleted", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);

  const logRef = aliceDb.collection(`users/${ALICE_UID}/tradeLogs`).doc("log_btc_01");
  await assertSucceeds(
    logRef.set({
      userId: ALICE_UID,
      symbol: "BTCUSDT",
      outcome: "EXECUTED_PAPER",
      executionMode: "PAPER",
      scoutSummary: "24h volume +34% above 7d mean",
      analystThesis: "Breakout supported by spot orderbook absorption",
      invalidationCondition: "1h close below 94200",
      skepticVerdict: "PASS_WITH_WARNINGS: elevated funding",
      riskDecision: "Approved $1000 notional, 1.8% risk",
      executorReport: "Filled at 95400",
      direction: "LONG",
      approvedNotionalUsd: 1000.0,
      fillPrice: 95400.0,
      fillQuantity: 0.01048,
      stopLoss: 94200.0,
      takeProfit: 97800.0,
      status: "OPEN",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Closing an OPEN trade log with realized loss succeeds
  await assertSucceeds(
    logRef.update({
      status: "CLOSED",
      exitPrice: 94150.0,
      realizedPnlUsd: -13.1,
      executorReport: "Closed on stop loss at 94150",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Trying to modify a CLOSED losing trade fails (terminal state locking)
  await assertFails(
    logRef.update({
      realizedPnlUsd: 500.0,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Trying to delete a losing trade fails!
  await assertFails(logRef.delete());

  // Bob cannot list Alice's logs
  await assertFails(bobDb.collection(`users/${ALICE_UID}/tradeLogs`).get());
});

test("TradePosition enforces OPEN -> CLOSED terminal transition and blocks deletion", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  const posRef = aliceDb.collection(`users/${ALICE_UID}/positions`).doc("pos_sol_01");
  await assertSucceeds(
    posRef.set({
      userId: ALICE_UID,
      symbol: "SOLUSDT",
      side: "LONG",
      quantity: 5.0,
      entryPrice: 180.0,
      notionalUsd: 900.0,
      stopLoss: 172.0,
      takeProfit: 198.0,
      invalidationCondition: "Break below 172 on 15m close",
      status: "OPEN",
      tradeLogId: "log_sol_01",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject tampering entryPrice during update
  await assertFails(
    posRef.update({
      status: "CLOSED_TP",
      entryPrice: 150.0,
      exitPrice: 198.0,
      realizedPnlUsd: 90.0,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Valid closure succeeds
  await assertSucceeds(
    posRef.update({
      status: "CLOSED_TP",
      exitPrice: 198.0,
      realizedPnlUsd: 90.0,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Re-opening or deleting fails
  await assertFails(posRef.delete());
  await assertFails(
    posRef.update({
      status: "OPEN",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
