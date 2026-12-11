"""Fresh required identity XML, with explicit method discovery. No synthetic DB claims."""
import argparse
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
    "auth-service:staffLoginProvidersTest": ("com.bf.auth.identity.StaffLoginProvidersPostgresTest", {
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
    }),
    "auth-service:platformTenantProvidersTest": ("com.bf.auth.identity.PlatformTenantProvidersPostgresTest", {
        "managementRequiresCompletedMfaAndDeniesTenantRoles",
        "searchDetailAndMetricsExposeNoCredentials",
        "proofBindsActorTenantStatusExactReasonAndExpiresInFiveMinutes",
        "expiredAndRevisionStaleProofsCannotChangeTenant",
        "expiryIsRecheckedAfterWaitingForTenantLock",
        "planChangeWaitingForTenantLockCannotUndoACommittedSuspension",
        "concurrentConfirmationHasOneEffectAndUnlockCannotReuseProof",
        "auditFailureRollsBackProofStatusAndRevisionTogether",
        "supportConsentExpiryAndUuidCaseAreEnforcedAcrossReplicas",
    }),
    "auth-service:mfaLifecyclePostgresTest": ("com.bf.auth.identity.MfaLifecyclePostgresTest", MFA_DATABASE),
    "auth-service:registrationLifecyclePostgresTest": ("com.bf.auth.identity.RegistrationLifecyclePostgresTest", REGISTRATION),
    "auth-service:identityProvidersTest": ("com.bf.auth.identity.IdentityLifecycleProvidersPostgresTest", PROVIDERS),
}

def verify(root, task, started, slice_name, run_id=None):
    if task not in TASKS or slice_name not in {"Registration", "All"}:
        raise ValueError("Unknown identity task/mode")
    cls, methods = TASKS[task]
    if task == "auth-service:identityProvidersTest" and slice_name == "All":
        methods = methods | MFA_PROVIDERS
    module, name = task.split(":")
    files = list((Path(root) / module / "build/test-results" / name).glob("TEST-*.xml"))
    if not files:
        raise ValueError("Required XML missing")
    discovered = set()
    total = 0
    for file in files:
        if file.stat().st_mtime < started:
            raise ValueError("Stale identity XML")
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
    if task in {"auth-service:identityProvidersTest", "auth-service:staffLoginProvidersTest", "auth-service:platformTenantProvidersTest"}:
        if run_id is None or not re.fullmatch("[a-f0-9]{32}", run_id):
            raise ValueError("Owned provider run ID required")
        cleanup_path = Path(root) / "build/qip-d02/providers" / run_id / "process-cleanup.json"
        if not cleanup_path.is_file() or cleanup_path.stat().st_mtime < started:
            raise ValueError("Fresh provider cleanup evidence missing")
        cleanup = json.loads(cleanup_path.read_text(encoding="utf-8"))
        if cleanup.get("runId") != run_id or cleanup.get("allStopped") is not True or len(cleanup.get("processIds", [])) != 4:
            raise ValueError("Owned providers were not all stopped")
    return total

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--task", required=True)
    parser.add_argument("--started", required=True)
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--slice", choices=["Registration", "All"], required=True)
    args = parser.parse_args()
    started = datetime.fromisoformat(args.started.replace("Z", "+00:00"))
    if started.tzinfo is None:
        raise ValueError("Timezone required")
    print("Required identity tests:", verify(args.root, args.task, started.timestamp(), args.slice, args.run_id))

if __name__ == "__main__":
    main()
