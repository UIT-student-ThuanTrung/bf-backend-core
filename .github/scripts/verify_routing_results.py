"""Validate fresh required-suite XML; synthetic validator fixtures are not DB evidence."""

import argparse
from datetime import datetime
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


TASKS = {"routing": {"order-service:routingProvidersTest": ["com.bf.order.integration.RoutingProvidersPostgresTest"]},
         "references": {"order-service:referenceProvidersTest": ["com.bf.order.integration.ReferenceProvidersPostgresTest"]}}
REQUIRED_METHODS = {
    "productCategoryAndConfiguredDefaultPrecedence", "missingAmbiguousAndInactiveRoutingFailClosed",
    "serviceCredentialsEnforceIdentityPurposeScopeAndNoFallback", "rotationRevocationAndRegistryExpiryFailClosed",
    "catalogFactsAreScopedAndCorrelated", "persistedRouteAgreesAcrossThreeProviders",
    "routeChangeRequiresConfirmationBeforeFirstSend", "exactReplayPrecedesLiveTargetValidation",
    "conflictingReplayAndLegacyReconciliationNeverAck", "concurrentDuplicatesCreateOneTicket",
    "receiverRollbackLeavesNoReceipt", "receiverRejectionIsDurableAndQuarantined",
    "lostAckReplaysOriginalInstruction", "staleLeaseCannotAcknowledge", "providerOutageDoesNotCreateOrderItem",
    "manualDiningLineKeepsModeAndConsumesOnceOnReceipt",
    "waiterSeesOnlyConfirmedReadyLineForDiningTable",
    "paidTakeawayReachesReadyOnceWithMatchingQueueAndParts",
    "realtimeAppearsAfterCommitAndNeverForRollbackOrDeniedTarget", "takeawayAndEveryCommittedFieldParticipateInReplayProof",
    "missingForeignInactiveAndMismatchingNewTargetsHaveNoSideEffects", "committedOrderReplayPreservesRouteWithoutCallingLiveProviders",
    "missingAndAmbiguousRoutesDoNotPersistFailedMutationOrReplay", "legacyAndNewValidationProfilesCannotBypassEachOther"
}


REFERENCE_METHODS = set(['recipeRlsScopesUnfilteredSqlOnReusedConnection', 'actualPublishedRecipeIdentityAndVersion', 'missingBaseProducesIncompleteWithoutFabricatedIdentity', 'futureAndInactiveRecipesAreNotEffective', 'missingSelectedToppingRemainsExplicitlyIncomplete', 'displayOnlyNormalOptionNeedsNoIndependentRecipe', 'adjustsBaseAndNoChangeUseFrozenOptionConfiguration', 'missingAndNewNormalOptionConfigurationIsNotImplicitNoChange', 'invalidSelectionAndCardinalityNeverBecomeMissingFormula', 'corruptOwnerAndRecipeMetadataFailsClosed', 'crossTenantAndBranchCallsHaveNoMutation', 'missingAndInvalidCredentialsAreRejected', 'wrongServiceAudienceActionAndScopeAreRejected', 'expiredRevokedAndStaleRegistriesFailClosed', 'credentialRotationPreservesAuthorityWithoutCrossPurposeReuse', 'legacyAndEmployeeProfilesCannotBypassV2', 'providerOutageAndTimeoutNeverBecomeIncompleteSuccess', 'tamperedCorrelationAndScopeResponsesAreRejected', 'completeCaptureMatchesCommittedPartOutboxAndKitchen', 'incompleteSaleStoresWarningsAndNoInventedReferences', 'committedReplayNeverResolvesLatestRecipe', 'incompleteReplayStaysIncompleteAfterPublication', 'lostKitchenAckRetriesOriginalCapturedPayload', 'takeawayUsesSameCaptureAndDurableAckSemantics', 'orderCommitRollbackLeavesNoPartialReferencesOrEvents', 'legacyHistoryAndStoredReplayRemainUnchanged', 'changedCaptureWithSameEventIdentityConflicts', 'concurrentPublicationDoesNotMixRecipeSnapshotVersions', 'referenceReadsNeverWriteStockOrFinancialState', 'newerEffectiveFromPrecedesLargerOlderVersion', 'sameEffectiveFromSelectsHighestVersion', 'recipeLegacyAuthenticationAndCatalogWireBaselineAreDistinct', 'recipeTenantOnlyCredentialReadsMinimalActualCatalogProjection', 'recipeProductReferenceRejectsWrongCallerActionAndOtherProviderCredentials', 'recipeProductReferenceEnforcesTenantScopeAndRejectsIdentityHeaderSpoofing', 'missingExpiredRevokedAndStaleRecipeProductGrantsFailClosed', 'actualRecipeApplicationMapsRealCatalogEnvelopeThroughServiceTrust'])


def verify(root, suite, task, started):
    if suite not in TASKS or task not in TASKS[suite]:
        raise ValueError("Unknown suite/task combination")
    module, name = task.split(":")
    directory = Path(root) / module / "build/test-results" / name
    files = sorted(directory.glob("TEST-*.xml"))
    if not files:
        raise ValueError("Required XML missing")
    classes, methods, total = set(), {}, 0
    for path in files:
        if path.stat().st_mtime < started:
            raise ValueError("Stale required XML")
        node = ET.parse(path).getroot()
        if node.tag != "testsuite":
            raise ValueError("Unexpected XML root")
        cases = node.findall("testcase")
        if not cases or int(node.attrib["tests"]) != len(cases):
            raise ValueError("Empty or inconsistent required discovery")
        if any(int(node.attrib[k]) != 0 for k in ("failures", "errors", "skipped")):
            raise ValueError("Required suite has failures/errors/skips")
        for case in cases:
            if any(case.find(k) is not None for k in ("failure", "error", "skipped")):
                raise ValueError("Required testcase did not pass")
            cls = case.attrib["classname"]
            if cls not in TASKS[suite][task] or cls != node.attrib["name"]:
                raise ValueError("Wrong required test class")
            classes.add(cls)
            method = case.attrib["name"].split("(", 1)[0]
            if method in methods.setdefault(cls, set()):
                raise ValueError("Duplicate required testcase")
            methods[cls].add(method)
        total += len(cases)
    if classes != set(TASKS[suite][task]):
        raise ValueError("Required class missing")
    expected = REQUIRED_METHODS if suite == "routing" else REFERENCE_METHODS
    required_class = TASKS[suite][task][0]
    if expected != methods.get(required_class, set()):
        raise ValueError("Required routing acceptance methods missing")
    return {"suite": suite, "task": task, "tests": total, "skipped": 0,
            "xml": [str(p.relative_to(root)) for p in files]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    parser.add_argument("--suite", choices=TASKS, required=True)
    parser.add_argument("--task", required=True)
    parser.add_argument("--started", required=True, help="Timezone-aware ISO timestamp")
    args = parser.parse_args()
    try:
        started = datetime.fromisoformat(args.started.replace("Z", "+00:00"))
        if started.tzinfo is None:
            raise ValueError("Timestamp requires timezone")
        result = verify(args.root, args.suite, args.task, started.timestamp())
    except (ValueError, KeyError, OSError, ET.ParseError):
        print("Required routing XML validation failed (missing/stale/incomplete/unsuccessful)", file=sys.stderr)
        return 1
    print(json.dumps(result, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
