const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_reader_1";
const BOB_UID = "bob_reader_2";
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
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

function sampleBook(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    title: "Мастер и Маргарита",
    author: "Михаил Булгаков",
    format: "FB2",
    language: "ru",
    description: "Роман о добре, зле и любви.",
    fileChecksum: "abc123def456",
    fileSizeBytes: 512000,
    localFileName: "book_1.fb2",
    totalChapters: 32,
    totalUnits: 1200,
    currentChapterIndex: 0,
    currentParagraphIndex: 0,
    progressPercent: 0,
    status: "UNREAD",
    favorite: false,
    sampleBook: false,
    lastOpenedAt: now,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

test("Unauthenticated users cannot read or write any collection", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection(`users/${ALICE_UID}/books`).get());
  await assertFails(unauth.doc(`users/${ALICE_UID}/books/book_1`).set(sampleBook(ALICE_UID)));
  await assertFails(unauth.collection(`users/${ALICE_UID}/annotations`).get());
  await assertFails(unauth.collection(`users/${ALICE_UID}/vocabulary`).get());
  await assertFails(unauth.doc(`users/${ALICE_UID}/settings/reader`).get());
});

test("Owner can create, update progress, query, and delete books; cross-user blocked", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();

  await assertSucceeds(alice.doc(`users/${ALICE_UID}/books/book_1`).set(sampleBook(ALICE_UID)));
  await assertSucceeds(alice.collection(`users/${ALICE_UID}/books`).get());

  // Partial progress update
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/books/book_1`).update({
      currentChapterIndex: 3,
      currentParagraphIndex: 14,
      progressPercent: 12.5,
      status: "READING",
      favorite: true,
      lastOpenedAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field & extra id field
  await assertFails(
    alice.doc(`users/${ALICE_UID}/books/book_2`).set({
      ...sampleBook(ALICE_UID),
      id: "book_2",
    })
  );
  await assertFails(
    alice.doc(`users/${ALICE_UID}/books/book_1`).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  // Reject future timestamp
  await assertFails(
    alice.doc(`users/${ALICE_UID}/books/book_3`).set(
      sampleBook(ALICE_UID, { createdAt: new Date(Date.now() + 60000) })
    )
  );
  // Cross-user isolation
  await assertFails(bob.doc(`users/${ALICE_UID}/books/book_1`).get());
  await assertFails(bob.collection(`users/${ALICE_UID}/books`).get());
  await assertFails(bob.doc(`users/${ALICE_UID}/books/book_1`).delete());

  await assertSucceeds(alice.doc(`users/${ALICE_UID}/books/book_1`).delete());
});

test("Annotations: valid CRUD, immutable bookId/createdAt, cross-user blocked", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/annotations/ann_1`).set({
      userId: ALICE_UID,
      bookId: "book_1",
      bookTitle: "Мастер и Маргарита",
      bookAuthor: "Михаил Булгаков",
      kind: "HIGHLIGHT",
      chapterIndex: 1,
      paragraphIndex: 4,
      chapterTitle: "Глава 1",
      quoteText: "Рукописи не горят.",
      noteText: "Ключевая фраза романа",
      colorKey: "AMBER",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(alice.collection(`users/${ALICE_UID}/annotations`).get());
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/annotations/ann_1`).update({
      noteText: "Обновлённая заметка",
      colorKey: "SAGE",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    alice.doc(`users/${ALICE_UID}/annotations/ann_1`).update({
      bookId: "other_book",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(bob.doc(`users/${ALICE_UID}/annotations/ann_1`).get());
  await assertSucceeds(alice.doc(`users/${ALICE_UID}/annotations/ann_1`).delete());
});

test("Vocabulary & reader settings enforce schema bounds and ownership", async () => {
  const alice = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bob = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/vocabulary/voc_1`).set({
      userId: ALICE_UID,
      word: "ephemeral",
      translation: "мимолётный",
      definition: "Lasting for a very short time.",
      synonyms: "fleeting, transient",
      contextSentence: "An ephemeral moment of stillness.",
      sourceLang: "English",
      targetLang: "Русский",
      bookId: "book_1",
      bookTitle: "Sample",
      mastered: false,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/vocabulary/voc_1`).update({
      mastered: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reader settings
  await assertSucceeds(
    alice.doc(`users/${ALICE_UID}/settings/reader`).set({
      userId: ALICE_UID,
      theme: "SEPIA",
      fontFamily: "LITERATA",
      fontSizeSp: 18,
      lineHeightMultiplier: 1.55,
      horizontalMarginDp: 20,
      paragraphSpacingDp: 12,
      justifyText: true,
      pageMode: "PAGED",
      ttsSpeed: 1.0,
      ttsPitch: 1.0,
      targetLanguage: "Русский",
      updatedAt: now,
    })
  );
  await assertFails(
    alice.doc(`users/${ALICE_UID}/settings/other`).set({
      userId: ALICE_UID,
      theme: "SEPIA",
      fontFamily: "LITERATA",
      fontSizeSp: 18,
      lineHeightMultiplier: 1.55,
      horizontalMarginDp: 20,
      paragraphSpacingDp: 12,
      justifyText: true,
      pageMode: "PAGED",
      ttsSpeed: 1.0,
      ttsPitch: 1.0,
      targetLanguage: "Русский",
      updatedAt: now,
    })
  );
  await assertFails(bob.doc(`users/${ALICE_UID}/settings/reader`).get());
  await assertFails(
    alice.doc(`users/${ALICE_UID}/settings/reader`).update({
      fontSizeSp: 99,
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
