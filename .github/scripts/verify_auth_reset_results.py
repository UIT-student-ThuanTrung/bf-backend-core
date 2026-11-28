"""Fail closed on incomplete, stale or unbound password-reset provider evidence."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import re
import xml.etree.ElementTree as ET

METHODS = {
    "sameTokenAcrossReplicasCommitsOneReset", "consumedTokenReplayCannotChangePassword",
    "expiryAfterTokenLockWaitCannotCommit", "resetPasswordFailureRollsBackConsumption",
    "revocationAuditFailureRollsBackPasswordAndConsumption", "transactionCommitFailureDoesNotAcknowledgeSuccess",
    "committedResetRevokesOldJwtAcrossReplicas", "lostResetResponseDoesNotAllowSecondPasswordChange",
    "invalidExpiredAndValidationOnlyHaveNoEffects", "concurrentDistinctUsersRemainIndependent",
}
TASK = "auth-service:passwordResetProvidersPostgresTest"
CLASS = "com.bf.auth.identity.PasswordResetProvidersPostgresTest"


def verify(root, task, started, run_id):
    if task != TASK or not re.fullmatch(r"[a-f0-9]{32}", run_id or ""):
        raise ValueError("Exact task and owned run required")
    directory = Path(root) / "auth-service/build/test-results/passwordResetProvidersPostgresTest"
    files = list(directory.glob("TEST-*.xml"))
    if len(files) != 1 or files[0].stat().st_mtime < started:
        raise ValueError("Exactly one fresh report required")
    xml = ET.parse(files[0]).getroot()
    if xml.tag != "testsuite" or xml.get("name") != CLASS:
        raise ValueError("Exact provider class required")
    if any(int(xml.get(key, "-1")) != 0 for key in ("failures", "errors", "skipped")):
        raise ValueError("Required methods must pass without skips")
    cases = list(xml.iter("testcase"))
    methods = [case.get("name", "").removesuffix("()") for case in cases]
    if int(xml.get("tests", "0")) != len(METHODS) or len(methods) != len(METHODS) or set(methods) != METHODS:
        raise ValueError("Exact ten-method manifest required")
    if any(case.get("classname") != CLASS or any(node.tag in {"failure", "error", "skipped"} for node in case) for case in cases):
        raise ValueError("Rejected testcase")
    # The shared, unmodified actual-provider fixture owns this cleanup location.
    cleanup = Path(root) / "build/qip-d02/providers" / run_id / "process-cleanup.json"
    if not cleanup.is_file() or cleanup.stat().st_mtime < started:
        raise ValueError("Fresh process-cleanup proof required")
    data = json.loads(cleanup.read_text(encoding="utf-8"))
    pids = data.get("processIds", [])
    if (data.get("runId") != run_id or data.get("allStopped") is not True or len(pids) != 4
            or len(set(pids)) != 4 or any(type(pid) is not int or pid <= 0 for pid in pids)):
        raise ValueError("Exact four owned providers must stop")
    return len(methods)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", required=True)
    parser.add_argument("--task", required=True, choices=[TASK])
    parser.add_argument("--started", required=True)
    parser.add_argument("--run-id", required=True)
    args = parser.parse_args()
    print("Required reset methods:", verify(args.root, args.task,
          datetime.fromisoformat(args.started.replace("Z", "+00:00")).timestamp(), args.run_id))
