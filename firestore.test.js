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

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastDate(offsetMs = 5000) {
  return new Date(Date.now() - offsetMs);
}

function validBookPayload(userId) {
  const ts = pastDate(10000);
  return {
    userId,
    title: "Война и мир",
    author: "Лев Толстой",
    format: "EPUB",
    language: "ru",
    fileChecksum: "sha256_abc123",
    fileSizeBytes: 1024000,
    totalChapters: 12,
    totalUnits: 240,
    currentChapterIndex: 0,
    currentParagraphIndex: 0,
    progressPercent: 0.0,
    status: "UNREAD",
    favorite: false,
    sampleBook: false,
    lastOpenedAt: ts,
    createdAt: ts,
    updatedAt: ts,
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

test("Unauthenticated users cannot read or write any user collection", async () => {
  const db = testEnv.unauthenticatedContext().firestore();
  await assertFails(db.collection(`users/${ALICE_UID}/books`).get());
  await assertFails(db.doc(`users/${ALICE_UID}/books/book_1`).set(validBookPayload(ALICE_UID)));
  await assertFails(db.collection(`users/${ALICE_UID}/annotations`).get());
  await assertFails(db.collection(`users/${ALICE_UID}/vocabulary`).get());
  await assertFails(db.doc(`users/${ALICE_UID}/settings/reader`).get());
});

test("Owner can list, create, update progress, toggle favorite, and delete books", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/books`).get());
  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/books/book_1`).set(validBookPayload(ALICE_UID))
  );
  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/books/book_1`).update({
      currentChapterIndex: 2,
      currentParagraphIndex: 14,
      progressPercent: 25.5,
      status: "READING",
      lastOpenedAt: pastDate(1000),
      updatedAt: pastDate(1000),
    })
  );
  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/books/book_1`).update({
      favorite: true,
      updatedAt: pastDate(500),
    })
  );
  await assertSucceeds(aliceDb.doc(`users/${ALICE_UID}/books/book_1`).delete());
});

test("Rejects extra @DocumentId field, future timestamps, immutable createdAt mutation, and cross-user access", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/books/book_bad_id`).set({
      ...validBookPayload(ALICE_UID),
      id: "book_bad_id",
    })
  );

  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/books/book_future`).set({
      ...validBookPayload(ALICE_UID),
      createdAt: new Date(Date.now() + 60000),
    })
  );

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/books/book_1`).set(validBookPayload(ALICE_UID))
  );

  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/books/book_1`).update({
      createdAt: pastDate(100),
      updatedAt: pastDate(100),
    })
  );

  await assertFails(bobDb.doc(`users/${ALICE_UID}/books/book_1`).get());
  await assertFails(bobDb.collection(`users/${ALICE_UID}/books`).get());
  await assertFails(
    bobDb.doc(`users/${ALICE_UID}/books/book_1`).update({
      favorite: true,
      updatedAt: pastDate(100),
    })
  );
});

test("Owner can manage annotations, vocabulary, and reader settings", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ts = pastDate(5000);

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/annotations/ann_1`).set({
      userId: ALICE_UID,
      bookId: "book_1",
      bookTitle: "Война и мир",
      bookAuthor: "Лев Толстой",
      kind: "HIGHLIGHT",
      chapterIndex: 0,
      paragraphIndex: 3,
      chapterTitle: "Глава 1",
      quoteText: "Всё счастливые семьи похожи друг на друга",
      colorKey: "AMBER",
      createdAt: ts,
      updatedAt: ts,
    })
  );
  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/annotations/ann_1`).update({
      noteText: "Интересная мысль",
      colorKey: "SAGE",
      kind: "NOTE",
      updatedAt: pastDate(500),
    })
  );

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/vocabulary/voc_1`).set({
      userId: ALICE_UID,
      word: "ephemeral",
      translation: "мимолётный",
      definition: "Длящийся очень недолго",
      contextSentence: "An ephemeral moment.",
      sourceLang: "Английский",
      targetLang: "Русский",
      mastered: false,
      createdAt: ts,
      updatedAt: ts,
    })
  );
  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/vocabulary/voc_1`).update({
      mastered: true,
      updatedAt: pastDate(500),
    })
  );

  await assertSucceeds(
    aliceDb.doc(`users/${ALICE_UID}/settings/reader`).set({
      userId: ALICE_UID,
      theme: "SEPIA",
      fontFamily: "LITERATA",
      fontSizeSp: 19,
      lineHeightMultiplier: 1.6,
      horizontalMarginDp: 22,
      paragraphSpacingDp: 12,
      justifyText: true,
      pageMode: "PAGED",
      ttsSpeed: 1.0,
      ttsPitch: 1.0,
      targetLanguage: "Русский",
      updatedAt: ts,
    })
  );
  await assertFails(
    aliceDb.doc(`users/${ALICE_UID}/settings/other`).set({
      userId: ALICE_UID,
      theme: "SEPIA",
      fontFamily: "LITERATA",
      fontSizeSp: 19,
      lineHeightMultiplier: 1.6,
      horizontalMarginDp: 22,
      paragraphSpacingDp: 12,
      justifyText: true,
      pageMode: "PAGED",
      ttsSpeed: 1.0,
      ttsPitch: 1.0,
      targetLanguage: "Русский",
      updatedAt: ts,
    })
  );
});
