"""Fresh required identity XML, with explicit method discovery. No synthetic DB claims."""
import argparse
import hashlib
import json
import re
from datetime import datetime
from pathlib import Path
import xml.etree.ElementTree as ET

REGISTRATION = {
    "additiveMigrationsPreserveLegacyIdentityAndIssueNoGrants",
    "revisionTracksPasswordStatusRoleMembershipAndAbaChanges",
    "challengeCompletionRollsBackAndNeverPersistsRawProof",
    "expiryIsCheckedAfterWaitingForTheChallengeLock",
    "runtimeRoleCannotChangeSchemaAndMigrationDoesNotBootstrapAccounts",
}
PROVIDERS = {
    "registrationRequiresProofAndRejectsForeignPendingAccounts",
    "actualTwoReplicaOnboardingAndLostAckReplayHaveOneCommittedEffect",
    "foreignActiveLockedStaffAndAdminAccountsCannotBeMutated",
    "expiryRevisionAndRollbackRejectWithoutPartialStore",
    "duplicateCodeDoesNotConsumeProofOrLosePendingIdentity",
    "committedReceiptExpiresAndNeverAuthorizesAnotherStore",
    "directAuthAndSpoofedHeadersCannotReplaceTheProof",
    "proofStorageFailureRollsBackTheFirstStep",
    "ownerLoginSwitchAndRealJwksRemainCompatible",
    "staffPublicLoginIssuesPersistedIdentityThroughActualProviders",
    "staffSameUsernameCredentialsRemainIsolatedAcrossTenants",
    "staffSpoofedIdentityHeadersNeverEstablishAuthority",
    "staffAssignedAndUnassignedBranchSelectionStaysTenantBound",
    "staffInvalidCredentialsAndContextsNeverIssueTokens",
    "staffAuthenticatedFollowupCannotReadForeignTenantViaSpoofing",
}
MFA_PROVIDERS = {
    'mfaPendingSetupRetryExpiresAfterBootstrapGrantLockWait',
    'mfaEmailFirstCollisionAndUsernameOnlyResolveTheCorrectAccount',
    'mfaAuditRollbackNeverReturnsJwtOrInstallsFactor',
    'mfaBootstrapIsExplicitAndNewFactorIsEncrypted',
    'mfaChallengeChurnPreservesAccountBudgetAcrossInstances',
    'mfaConcurrentCompletionIssuesOneJwtAndAudit',
    'mfaDatabaseOutageFailsClosedAndRecoveryPreservesConsumeState',
    'mfaExpiryIsRecheckedAfterWaitingForTheAccountLock',
    'mfaKeysRotationTamperAndMissingKeysFailWithoutDowngrade',
    'mfaPasswordStageCannotReplaceFactorAndExistingLoginWorks',
    'mfaRedisOutageDoesNotResurrectExpiredOrConsumedProofs',
    'mfaRevokedBootstrapAndCrossPurposeCredentialsCannotEnroll',
    'mfaSecurityChangesAndLegacyFormatsNeverBecomeEnrollment',
}
MFA_DATABASE = {
    'bootstrapIssuanceAndRebindingAreDeniedToRuntime',
    'challengeChurnPreservesEpisodeDeadlineAndFailedBudget',
    'concurrentFailuresCannotExceedAccountOrChallengeCap',
    'encryptedFactorTransitionsInvalidateChallengesWithoutRewritingLegacySecret',
    'factorInstallAndBootstrapConsumeRollbackTogether',
    'failedAttemptCommitsBeforeAuthenticationErrorIsThrown',
}
TASKS = {
    "auth-service:ownerMfaPostgresTest": (
        "com.bf.auth.identity.OwnerMfaPostgresTest",
        {"enrollmentVerificationAndBackupRecoveryPreserveAuthorizationAndRevokeSessions"},
    ),
    "auth-service:mfaLifecyclePostgresTest": ("com.bf.auth.identity.MfaLifecyclePostgresTest", MFA_DATABASE),
    "auth-service:registrationLifecyclePostgresTest": ("com.bf.auth.identity.RegistrationLifecyclePostgresTest", REGISTRATION),
    "auth-service:identityProvidersTest": ("com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest", PROVIDERS),
}

STAFF_LOGIN = {
    "fiveFailuresCommitAcrossReplicasAndCorrectPinCannotBypassLock",
    "expiredLockRestartsCounterAndSuccessfulLoginClearsFailures",
    "concurrentWrongPinsHaveOneSharedFiveAttemptBudget",
    "managerUsesSixDigitsAndPasswordOrPlatformRolesCannotUseStaffLogin",
    "refreshRotatesOnceAcrossReplicasWithAbsoluteEightHourDeadline",
    "concurrentRefreshHasOneWinnerAndNoExtraAccessEffect",
    "logoutOfEarlierAccessTokenRevokesRotatedSession",
    "passwordStatusRoleBranchAndTenantChangesInvalidateRefresh",
    "expiredRefreshAndForgedTenantHeadersCannotSelectAnotherIdentity",
    "ownerOrSameBranchManagerCanUnlockWithoutActivatingDisabledStaff",
    "tenantLockoutsRemainSeparateAndRuntimeRlsDeniesForeignRows",
    "failedAccessMappingInsertRollsBackRefreshRotationAndAllowsRetry",
    "ownerCanUseAndLeaveAnOwnedSecondTenantButCannotSelectAForeignTenant",
    "ownerPasswordFailuresShareFifteenMinuteLockAcrossReplicas",
    "unassignedStaffRefreshKeepsOriginalEffectiveBranch",
    "missingWorkingBranchNeverIssuesAccessOrRefreshCredentials",
}
STAFF_TASK = "auth-service:staffLoginProvidersTest"
PLATFORM_TASK = "auth-service:platformTenantProvidersTest"
PLATFORM_TENANTS = {
    "auditFailureRollsBackProofStatusAndRevisionTogether",
    "concurrentConfirmationHasOneEffectAndUnlockCannotReuseProof",
    "expiredAndRevisionStaleProofsCannotChangeTenant",
    "expiryIsRecheckedAfterWaitingForTenantLock",
    "managementRequiresCompletedMfaAndDeniesTenantRoles",
    "planChangeWaitingForTenantLockCannotUndoACommittedSuspension",
    "proofBindsActorTenantStatusExactReasonAndExpiresInFiveMinutes",
    "searchDetailAndMetricsExposeNoCredentials",
    "supportConsentExpiryAndUuidCaseAreEnforcedAcrossReplicas",
}
TASKS[PLATFORM_TASK] = ("com.bf.auth.identity.PlatformTenantProvidersPostgresTest", PLATFORM_TENANTS)
PROVIDER_TASKS = {"auth-service:identityProvidersTest", STAFF_TASK, PLATFORM_TASK}
TASKS[STAFF_TASK] = ("com.bf.auth.identity.StaffLoginProvidersPostgresTest", STAFF_LOGIN)

BRANCH_TASK = "auth-service:branchContextProvidersTest"
BRANCH_CONTEXT = {
    "disabledActorAndSuspendedTenantFailClosed",
    "foreignInactiveAndUnknownTargetsHaveSameGeneric404",
    "gatewayIgnoresForgedBranchAndTenantHeaders",
    "invalidBodyAndMissingCredentialAreRejected",
    "noAssignedBranchReturnsRecoverableEmptyListWithoutGrant",
    "ownerCurrentOwnedTenantOverridesHomeTenantAndAssignment",
    "ownerListsOnlyActiveCurrentTenantBranchesAndSwitchesAcrossReplicas",
    "ownerLosingTenantOwnershipCannotListOrSwitch",
    "platformAndSupportCredentialsCannotAccessBranchContext",
    "revokedCredentialCannotListOrMintReplacementToken",
    "staffListsOnlyAssignedActiveBranchAndCannotSwitch",
    "staleStaffAssignmentCannotExposeAnotherBranch",
}
TASKS[BRANCH_TASK] = ("com.bf.auth.identity.BranchContextProvidersPostgresTest", BRANCH_CONTEXT)
PROVIDER_TASKS.add(BRANCH_TASK)


POS_DEVICE_TASK = "auth-service:posDeviceProvidersTest"
POS_DEVICE_METHODS = {
    'anonymousOtherRolesAndInvalidRegistrationNeverCreateDevices',
    'concurrentBindHasOneStableFamilyDeviceAndNoDuplicateAudit',
    'deviceRevocationRejectsBoundAccessAndRefreshAcrossReplicasOnlyForThatDevice',
    'failedAuditRollsBackRegistrationAndSameOperationCanSafelyRetry',
    'foreignTenantBranchAndSpoofedHeadersCannotSelectDeviceAuthority',
    'managementRegistrationIsIdempotentAndCashierCannotRegisterOrRevoke',
    'nativeRlsAndImmutableBindingAuditProtectDeviceContext',
    'serverBindingSurvivesRefreshRotationWithoutMintingOrExtendingCredentials',
}
TASKS[POS_DEVICE_TASK] = ("com.bf.auth.identity.PosDeviceProvidersPostgresTest", POS_DEVICE_METHODS)
PROVIDER_TASKS.add(POS_DEVICE_TASK)


def expected_tasks(slice_name):
    if slice_name == "PosDevice":
        return [POS_DEVICE_TASK]
    if slice_name == "Registration":
        return ["auth-service:registrationLifecyclePostgresTest", "auth-service:identityProvidersTest"]
    if slice_name == "All":
        return ["auth-service:registrationLifecyclePostgresTest", "auth-service:mfaLifecyclePostgresTest",
                "auth-service:ownerMfaPostgresTest", "auth-service:identityProvidersTest", STAFF_TASK, PLATFORM_TASK, BRANCH_TASK]
    raise ValueError("Unknown identity slice")


def timestamp(value):
    parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    if parsed.tzinfo is None:
        raise ValueError("Timezone required")
    return parsed.timestamp()


def verify_cleanup(path, started, run_id, ended=None):
    if run_id is None or not re.fullmatch("[a-f0-9]{32}", run_id):
        raise ValueError("Owned provider run ID required")
    if not path.is_file() or path.stat().st_mtime < started:
        raise ValueError("Fresh provider cleanup evidence missing")
    if ended is not None and path.stat().st_mtime > ended:
        raise ValueError("Provider cleanup outside task interval")
    cleanup = json.loads(path.read_text(encoding="utf-8"))
    pids = cleanup.get("processIds", [])
    if (cleanup.get("runId") != run_id or cleanup.get("allStopped") is not True
            or len(pids) != 4 or len(set(pids)) != 4
            or any(type(pid) is not int or pid <= 0 for pid in pids)):
        raise ValueError("Owned providers were not all stopped")
    return cleanup

def verify(root, task, started, slice_name, run_id=None, evidence=None, ended=None):
    if task not in TASKS or slice_name not in {"Registration", "All", "PosDevice"}:
        raise ValueError("Unknown identity task/mode")
    if task not in expected_tasks(slice_name):
        raise ValueError("Task is not permitted in identity slice")
    cls, methods = TASKS[task]
    if task == "auth-service:identityProvidersTest" and slice_name == "All":
        methods = methods | MFA_PROVIDERS
    module, name = task.split(":")
    files = list((Path(root) / module / "build/test-results" / name).glob("TEST-*.xml"))
    if not files:
        raise ValueError("Required XML missing")
    discovered = set()
    total = 0
    hashes = {}
    for file in files:
        if file.stat().st_mtime < started:
            raise ValueError("Stale identity XML")
        if ended is not None and file.stat().st_mtime > ended:
            raise ValueError("Identity XML outside task interval")
        hashes[file.name] = hashlib.sha256(file.read_bytes()).hexdigest()
        node = ET.parse(file).getroot()
        cases = node.findall("testcase")
        if node.attrib["name"] != cls or not cases or int(node.attrib["tests"]) != len(cases):
            raise ValueError("Wrong/empty identity class")
        if any(int(node.attrib[k]) for k in ("errors", "failures", "skipped")):
            raise ValueError("Identity suite is not clean")
        for case in cases:
            if case.attrib["classname"] != cls or any(case.find(k) is not None for k in ("failure", "error", "skipped")):
                raise ValueError("Identity case did not pass")
            method = case.attrib["name"].split("(", 1)[0]
            if method in discovered:
                raise ValueError("Duplicate identity method")
            discovered.add(method)
        total += len(cases)
    if not methods <= discovered:
        raise ValueError("Required identity methods missing")
    if task == STAFF_TASK and discovered != methods:
        raise ValueError("Unexpected staff login methods")
    if task == PLATFORM_TASK and discovered != methods:
        raise ValueError("Unexpected platform tenant methods")
    if task == BRANCH_TASK and discovered != methods:
        raise ValueError("Unexpected branch context methods")
    if task == POS_DEVICE_TASK and discovered != methods:
        raise ValueError("Unexpected POS device methods")
    if task in PROVIDER_TASKS:
        if evidence is None:
            if task in {STAFF_TASK, PLATFORM_TASK, BRANCH_TASK, POS_DEVICE_TASK}:
                raise ValueError("Task-attributed provider cleanup evidence required")
            cleanup_path = Path(root) / "build/qip-d02/providers" / run_id / "process-cleanup.json" if run_id else Path(root) / "missing"
            verify_cleanup(cleanup_path, started, run_id, ended)
        else:
            evidence = Path(evidence)
            receipt = json.loads(evidence.read_text(encoding="utf-8"))
            if (receipt.get("task") != task or receipt.get("runId") != run_id
                    or timestamp(receipt["startUtc"]) != started
                    or ended is None or timestamp(receipt["endUtc"]) != ended):
                raise ValueError("Wrong task/run/interval attribution")
            cleanup_path = evidence.parent / "process-cleanup.json"
            verify_cleanup(cleanup_path, started, run_id, ended)
            if (receipt.get("cleanupSha256", "").lower()
                    != hashlib.sha256(cleanup_path.read_bytes()).hexdigest()
                    or receipt.get("reportSha256") != hashes):
                raise ValueError("Task evidence hashes differ")
    return total


def verify_suite(root, ledger_path, slice_name, run_id):
    ledger_path = Path(ledger_path)
    ledger = json.loads(ledger_path.read_text(encoding="utf-8"))
    tasks = ledger.get("tasks", [])
    if (not re.fullmatch("[a-f0-9]{32}", run_id) or ledger.get("runId") != run_id
            or ledger.get("slice") != slice_name or ledger.get("cleanup") != "PASS"
            or ledger.get("status") not in {"VERIFIED_TASKS", "PASS"}
            or [task.get("task") for task in tasks] != expected_tasks(slice_name)):
        raise ValueError("Incomplete identity suite/task attribution")
    total = 0
    previous_end = 0
    for result in tasks:
        task = result["task"]
        started, ended = timestamp(result["startUtc"]), timestamp(result["endUtc"])
        if result.get("exitCode") != 0 or result.get("validation") != "PASS" or ended < started or started < previous_end:
            raise ValueError("Identity task failed or intervals overlap")
        previous_end = ended
        evidence = None
        if task in PROVIDER_TASKS:
            relative = "evidence/" + task.replace(":", "-") + "/execution.json"
            if result.get("taskEvidence") != relative:
                raise ValueError("Wrong task evidence path")
            evidence = ledger_path.parent / relative
        count = verify(root, task, started, slice_name, run_id, evidence, ended)
        module, name = task.split(":")
        raw_reports = {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                       for p in (Path(root) / module / "build/test-results" / name).glob("TEST-*.xml")}
        reports = result.get("reports", [])
        if len(reports) != len(raw_reports) or {r["source"]: r["sourceSha256"].lower() for r in reports} != raw_reports:
            raise ValueError("Identity report manifest differs")
        for report in reports:
            archive = ledger_path.parent / "reports" / task.replace(":", "-") / report["source"]
            if hashlib.sha256(archive.read_bytes()).hexdigest() != report.get("archiveSha256"):
                raise ValueError("Archived identity report differs")
        total += count
    if total != (8 if slice_name == "PosDevice" else 77 if slice_name == "All" else 20):
        raise ValueError("Unexpected identity suite discovery")
    return total

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--task")
    parser.add_argument("--started")
    parser.add_argument("--ended")
    parser.add_argument("--evidence", type=Path)
    parser.add_argument("--suite-ledger", type=Path)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--slice", choices=["Registration", "All", "PosDevice"], required=True)
    args = parser.parse_args()
    if args.suite_ledger:
        if args.task or args.started or args.ended or args.evidence:
            raise ValueError("Suite verification cannot select an individual task")
        count = verify_suite(args.root, args.suite_ledger, args.slice, args.run_id)
    else:
        count = verify(args.root, args.task, timestamp(args.started), args.slice, args.run_id,
                       args.evidence, timestamp(args.ended) if args.ended else None)
    print("Required identity tests:", count)

if __name__ == "__main__":
    main()
