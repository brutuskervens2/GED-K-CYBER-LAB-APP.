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
const ADMIN_UID = "admin_kervens";
const ADMIN_EMAIL = "brutuskervens2@gmail.com";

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

function nowPast() {
  return new Date(Date.now() - 2000);
}

test("Unauthenticated context: cannot read or write any collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("clients").get());
  await assertFails(unauthDb.collection("devices").get());
  await assertFails(unauthDb.collection("security_analyses").get());
  await assertFails(unauthDb.collection("kerry_messages").get());
});

test("Users: self-registration enforces USER role and PENDING status; prevents privilege escalation and ghost fields", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID, {
    email: "alice@example.com",
    email_verified: true,
  }).firestore();
  const ts = nowPast();

  // Valid registration
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      fullName: "Alice Operator",
      username: "alice_op",
      email: "alice@example.com",
      phone: "+15550100",
      role: "USER",
      status: "PENDING",
      notificationsEnabled: true,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Reject self-escalation to ACTIVE or ADMIN
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      status: "ACTIVE",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      role: "ADMIN",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Valid partial profile update
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      fullName: "Alice Cyber",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field / @DocumentId 'id'
  await assertFails(
    aliceDb.collection("users").doc("ghost_user").set({
      id: "ghost_user",
      userId: "ghost_user",
      fullName: "Ghost",
      username: "ghost",
      email: "ghost@example.com",
      phone: "1234",
      role: "USER",
      status: "PENDING",
      notificationsEnabled: true,
      createdAt: ts,
      updatedAt: ts,
    })
  );
});

test("Admin security & email spoofing test: verified admin succeeds; unverified spoof fails", async () => {
  const ts = nowPast();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      fullName: "Alice Operator",
      username: "alice_op",
      email: "alice@example.com",
      phone: "+15550100",
      role: "USER",
      status: "PENDING",
      notificationsEnabled: true,
      createdAt: ts,
      updatedAt: ts,
    });
  });

  // Spoofed unverified admin email MUST fail
  const spoofDb = testEnv.authenticatedContext("spoof_uid", {
    email: ADMIN_EMAIL,
    email_verified: false,
  }).firestore();
  await assertFails(spoofDb.collection("users").get());
  await assertFails(spoofDb.collection("users").doc(ALICE_UID).get());

  // Verified bootstrapped admin succeeds
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, {
    email: ADMIN_EMAIL,
    email_verified: true,
  }).firestore();
  await assertSucceeds(adminDb.collection("users").get());
  await assertSucceeds(
    adminDb.collection("users").doc(ALICE_UID).update({
      status: "ACTIVE",
      role: "ANALYST",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("PII & Multi-user isolation: cross-user read/write denied, scoped queries succeed, unfiltered non-admin queries fail", async () => {
  const ts = nowPast();
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("clients").doc("bob_client").set({
      userId: BOB_UID,
      name: "Bob Client",
      organization: "Bob Corp",
      email: "bob@corp.com",
      phone: "+15550199",
      sector: "Finance",
      status: "ACTIVE",
      createdAt: ts,
      updatedAt: ts,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("clients").doc("bob_client").get());
  await assertFails(aliceDb.collection("clients").get()); // unfiltered fails
  await assertSucceeds(aliceDb.collection("clients").where("userId", "==", ALICE_UID).get());
});

test("Consent-based device monitoring requires consentGranted == true", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ts = nowPast();

  // Reject missing consent
  await assertFails(
    aliceDb.collection("devices").doc("dev_no_consent").set({
      userId: ALICE_UID,
      deviceName: "Lab Phone",
      platform: "ANDROID",
      osVersion: "15",
      model: "Pixel",
      connectionStatus: "ONLINE",
      consentGranted: false,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Accept explicit consent
  await assertSucceeds(
    aliceDb.collection("devices").doc("dev_ok").set({
      userId: ALICE_UID,
      deviceName: "Lab Phone",
      platform: "ANDROID",
      osVersion: "15",
      model: "Pixel",
      connectionStatus: "ONLINE",
      consentGranted: true,
      consentText: "Explicit informed consent confirmed.",
      lastHeartbeat: ts,
      createdAt: ts,
      updatedAt: ts,
    })
  );
});

test("Forensic cases & evidence: parent case check, terminal state lock, and future timestamp rejection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ts = nowPast();

  // Future timestamp rejected
  await assertFails(
    aliceDb.collection("forensic_cases").doc("case_future").set({
      userId: ALICE_UID,
      caseNumber: "CASE-999",
      title: "Tampered Time",
      leadInvestigator: "Alice",
      status: "OPEN",
      createdAt: new Date(Date.now() + 60000),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Valid case
  await assertSucceeds(
    aliceDb.collection("forensic_cases").doc("case_1").set({
      userId: ALICE_UID,
      caseNumber: "CASE-101",
      title: "APK Investigation",
      leadInvestigator: "Alice",
      status: "OPEN",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Orphan evidence rejected
  await assertFails(
    aliceDb.collection("forensic_evidence").doc("ev_orphan").set({
      userId: ALICE_UID,
      caseId: "nonexistent_case",
      fileName: "sample.bin",
      mimeType: "application/octet-stream",
      fileSizeBytes: 1024,
      sha256Hash: "a".repeat(64),
      md5Hash: "b".repeat(32),
      integrityStatus: "VERIFIED",
      collectedAt: ts,
    })
  );

  // Valid evidence linked to case_1
  await assertSucceeds(
    aliceDb.collection("forensic_evidence").doc("ev_1").set({
      userId: ALICE_UID,
      caseId: "case_1",
      fileName: "sample.bin",
      mimeType: "application/octet-stream",
      fileSizeBytes: 1024,
      sha256Hash: "a".repeat(64),
      md5Hash: "b".repeat(32),
      integrityStatus: "VERIFIED",
      collectedAt: ts,
    })
  );

  // Close case -> terminal state locks further user edits
  await assertSucceeds(
    aliceDb.collection("forensic_cases").doc("case_1").update({
      status: "CLOSED",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    aliceDb.collection("forensic_cases").doc("case_1").update({
      title: "Reopened by non-admin",
      status: "OPEN",
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Kerry AI messages: user creates UNREAD; only admin can mark REVIEWED", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, {
    email: ADMIN_EMAIL,
    email_verified: true,
  }).firestore();
  const ts = nowPast();

  await assertSucceeds(
    aliceDb.collection("kerry_messages").doc("msg_1").set({
      userId: ALICE_UID,
      userFullName: "Alice",
      username: "alice_op",
      userEmail: "alice@example.com",
      userPhone: "+15550100",
      conversationId: "conv_1",
      prompt: "Explain WPA3 security",
      response: "WPA3 uses SAE...",
      languageCode: "en",
      reviewStatus: "UNREAD",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // User cannot mark their own message REVIEWED
  await assertFails(
    aliceDb.collection("kerry_messages").doc("msg_1").update({
      reviewStatus: "REVIEWED",
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Admin can review and list all Kerry messages
  await assertSucceeds(adminDb.collection("kerry_messages").get());
  await assertSucceeds(
    adminDb.collection("kerry_messages").doc("msg_1").update({
      reviewStatus: "REVIEWED",
      reviewedByAdmin: ADMIN_UID,
      updatedAt: new Date(Date.now() - 100),
    })
  );
});
