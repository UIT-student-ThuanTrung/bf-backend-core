"""Strict fresh revocation acceptance XML verification; no execution side effects."""
import argparse
import json
from pathlib import Path
import xml.etree.ElementTree as ET
from datetime import datetime

STORE = {
    "supportIssuanceRevalidatesAbsoluteExpiryAfterRowLockWait",
    "tokenRevokeRetryHasOneTombstoneAndAudit", "concurrentLogoutHasOneDurableEffect",
    "auditFailureRollsBackTombstone", "userRevokeIsIsolatedAndMonotonic",
    "tenantUnlockNeverRestoresPreviousRevision", "challengeOnlyChurnDoesNotRevokeAccessRevision",
    "persistedStateSurvivesStoreReconstruction", "requiredMetadataMissingDoesNotBecomeRevisionZero",
}
PROVIDERS = {
    "logoutIsEnforcedAcrossActualReplicas", "lostLogoutAcknowledgmentHasOneEffectAndSafeRetry",
    "userAndTenantRevocationStayIsolated", "tenantUnlockDoesNotResurrectOldJwt",
    "redisOutageCannotResurrectRevokedJwt", "databaseOutageFailsClosedAndRecoveryKeepsRevocation",
    "supportRevokeIsExactAndOrdinaryAdminSurvives", "supportInvalidBindingsAndEscalationAreDenied",
    "machineCredentialPurposeAndResultBindingAreEnforced", "authRestartKeepsDurableRevocations",
    "recipeDirectBearerAdmissionChecksRevocation", "tableConnectAndSubscribeCheckRevocation",
    "representativeHttpWorkloadRecordsLatencyAndDenials",
}
TASKS = {
    "auth-service:revocationStorePostgresTest": ("RevocationStorePostgresTest", STORE),
    "auth-service:revocationProvidersPostgresTest": ("RevocationProvidersPostgresTest", PROVIDERS),
}
def verify(root, task, started, run_id=None):
    cls, expected = TASKS[task]
    files = list((Path(root)/"auth-service/build/test-results"/task.split(":")[-1]).glob("TEST-*.xml"))
    if len(files) != 1:
        raise ValueError("Exactly one fresh acceptance report required")
    if files[0].stat().st_mtime < started:
        raise ValueError("Stale XML")
    xml = ET.parse(files[0]).getroot()
    if any(int(xml.get(k, "0")) for k in ("failures", "errors", "skipped")):
        raise ValueError("Required revocation failures/errors/skips")
    cases=list(xml.iter("testcase"))
    if int(xml.get("tests","0"))!=len(expected) or any(c.get("classname")!="com.bf.auth.identity."+cls for c in cases):
        raise ValueError("Exact testcase class/count required")
    methods = [c.get("name", "").removesuffix("()") for c in xml.iter("testcase")]
    if len(methods) != len(expected) or set(methods) != expected:
        raise ValueError("Exact method manifest mismatch")
    if not xml.get("name", "").endswith(cls) or any(list(c) and any(x.tag in ("failure", "error", "skipped") for x in c) for c in xml.iter("testcase")):
        raise ValueError("Wrong class or rejected testcase")
    if "Providers" in cls:
        if not run_id or len(run_id)!=32 or any(c not in "0123456789abcdef" for c in run_id):
            raise ValueError("Provider run identity required")
        cleanup=Path(root)/"build/qip-d03/providers"/run_id/"process-cleanup.json"
        if not cleanup.is_file() or cleanup.stat().st_mtime<started:
            raise ValueError("Fresh provider cleanup evidence required")
        evidence=json.loads(cleanup.read_text(encoding="utf8"))
        pids=evidence.get("processIds",[])
        if evidence.get("runId")!=run_id or evidence.get("allStopped") is not True or len(pids)<6 or len(set(pids))!=len(pids):
            raise ValueError("Actual provider cleanup incomplete")
    return len(methods)
if __name__ == "__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--root",required=True)
    parser.add_argument("--task",required=True,choices=TASKS)
    parser.add_argument("--started",required=True)
    parser.add_argument("--slice")
    parser.add_argument("--run-id")
    args=parser.parse_args()
    print("Required revocation methods:",verify(args.root,args.task,datetime.fromisoformat(args.started.replace("Z","+00:00")).timestamp(),args.run_id))
