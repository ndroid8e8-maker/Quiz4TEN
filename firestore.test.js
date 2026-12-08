const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastDate(msAgo = 2000) {
  return new Date(Date.now() - msAgo);
}

function validUserProfile(uid, overrides = {}) {
  const now = pastDate(5000);
  return {
    userId: uid,
    displayName: "Aarav Sharma",
    mobileNumber: "+919876543210",
    points: 0,
    totalEarnedPoints: 0,
    totalSpentPoints: 0,
    quizzesCompleted: 0,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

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

test("Unauthenticated users cannot read or write profiles, transactions, or submittedQuestions", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("pointTransactions").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("submittedQuestions").get()
  );
});

test("User registration: valid 0-point profile creation succeeds; spoofed points, invalid mobile, future timestamp, or ghost field fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  // Reject starting with free points
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .set(validUserProfile(ALICE_UID, { points: 500, totalEarnedPoints: 500 }))
  );

  // Reject invalid mobile number
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .set(validUserProfile(ALICE_UID, { mobileNumber: "abc123" }))
  );

  // Reject future timestamp
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .set(validUserProfile(ALICE_UID, { createdAt: new Date(Date.now() + 60000) }))
  );

  // Reject ghost field (shadow update / extra key)
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .set(validUserProfile(ALICE_UID, { isAdmin: true }))
  );

  // Reject creating another user's profile
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).set(validUserProfile(BOB_UID))
  );

  // Valid first-use registration succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID))
  );

  // Owner can get own profile, cannot list /users (PII protection)
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("users").get());
});

test("Cross-user PII isolation: Bob cannot read or mutate Alice's profile or subcollections", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      displayName: "Hijacked",
      updatedAt: pastDate(500),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("pointTransactions").get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("submittedQuestions").get()
  );
});

test("Points economy: earning 0..25 quiz pts and spending 10 (question) or 100 (PDF) succeed; cheating fails", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);

  // Seed user with 105 points
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx
      .firestore()
      .collection("users")
      .doc(ALICE_UID)
      .set(
        validUserProfile(ALICE_UID, {
          points: 105,
          totalEarnedPoints: 105,
          totalSpentPoints: 0,
          quizzesCompleted: 5,
        })
      );
  });

  // Action 2: Valid earn (+20 pts for 20 correct answers)
  await assertSucceeds(
    profileRef.update({
      points: 125,
      totalEarnedPoints: 125,
      quizzesCompleted: 6,
      updatedAt: pastDate(1000),
    })
  );

  // Reject earning > 25 points in a single quiz
  await assertFails(
    profileRef.update({
      points: 200,
      totalEarnedPoints: 200,
      quizzesCompleted: 7,
      updatedAt: pastDate(900),
    })
  );

  // Action 3: Valid spend 100 pts for PDF upload
  await assertSucceeds(
    profileRef.update({
      points: 25,
      totalSpentPoints: 100,
      updatedAt: pastDate(800),
    })
  );

  // Action 3: Valid spend 10 pts for adding a question
  await assertSucceeds(
    profileRef.update({
      points: 15,
      totalSpentPoints: 110,
      updatedAt: pastDate(700),
    })
  );

  // Reject spending invalid amount (e.g. 5 pts)
  await assertFails(
    profileRef.update({
      points: 10,
      totalSpentPoints: 115,
      updatedAt: pastDate(600),
    })
  );

  // Reject spending more than current balance (15 - 100 < 0)
  await assertFails(
    profileRef.update({
      points: -85,
      totalSpentPoints: 210,
      updatedAt: pastDate(500),
    })
  );

  // Reject mutating immutable createdAt
  await assertFails(
    profileRef.update({
      displayName: "New Name",
      createdAt: pastDate(100),
      updatedAt: pastDate(100),
    })
  );
});

test("Point transactions subcollection: valid ledger entries succeed and are immutable", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const txCol = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("pointTransactions");

  // Empty subcollection list query succeeds
  await assertSucceeds(txCol.get());

  // Valid quiz earn transaction
  await assertSucceeds(
    txCol.doc("tx_1").set({
      userId: ALICE_UID,
      type: "EARN_QUIZ",
      amount: 18,
      balanceAfter: 18,
      description: "Science Quiz (18/25 correct)",
      createdAt: pastDate(1000),
    })
  );

  // Valid PDF spend transaction (-100)
  await assertSucceeds(
    txCol.doc("tx_2").set({
      userId: ALICE_UID,
      type: "SPEND_PDF_UPLOAD",
      amount: -100,
      balanceAfter: 20,
      description: "Uploaded PDF: Physics_Ch1",
      createdAt: pastDate(900),
    })
  );

  // Reject invalid transaction amount for SPEND_ADD_QUESTION
  await assertFails(
    txCol.doc("tx_bad").set({
      userId: ALICE_UID,
      type: "SPEND_ADD_QUESTION",
      amount: -5,
      balanceAfter: 15,
      description: "Tampered spend",
      createdAt: pastDate(800),
    })
  );

  // Reject updating or deleting immutable transactions
  await assertFails(txCol.doc("tx_1").update({ amount: 25 }));
  await assertFails(txCol.doc("tx_1").delete());
});

test("Submitted questions subcollection: valid question create, sheet-sync update, and list succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const qCol = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("submittedQuestions");

  // Empty subcollection list query succeeds
  await assertSucceeds(qCol.get());

  const created = pastDate(2000);
  await assertSucceeds(
    qCol.doc("q_1").set({
      userId: ALICE_UID,
      subject: "Science",
      question: "What is the SI unit of electric current?",
      optionA: "Volt",
      optionB: "Ampere",
      optionC: "Ohm",
      optionD: "Watt",
      correctAnswer: "Ampere",
      syncedToSheet: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject question where correctAnswer does not match any option
  await assertFails(
    qCol.doc("q_bad").set({
      userId: ALICE_UID,
      subject: "Science",
      question: "What is the SI unit of resistance?",
      optionA: "Volt",
      optionB: "Ampere",
      optionC: "Ohm",
      optionD: "Watt",
      correctAnswer: "Joule",
      syncedToSheet: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Partial update marking syncedToSheet = true succeeds
  await assertSucceeds(
    qCol.doc("q_1").update({
      syncedToSheet: true,
      updatedAt: pastDate(500),
    })
  );

  // Reject updating question text after creation
  await assertFails(
    qCol.doc("q_1").update({
      question: "Altered question?",
      updatedAt: pastDate(400),
    })
  );
});
