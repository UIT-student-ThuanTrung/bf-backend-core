"""Validate fresh required-suite XML; synthetic validator fixtures are not DB evidence."""

import argparse
from datetime import datetime
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


TASKS = {
    "order": {"order-service:tenantIsolationTest": [
        "com.bf.order.persistence.OrderTenantPostgresTest",
        "com.bf.order.persistence.OrderBusinessPostgresTest",
        "com.bf.order.persistence.VietQrOrderPostgresTest"]},
    "cashflow-income": {"cashflow-service:orderPaymentPostgresTest": [
        "com.bf.cashflow.OrderPaymentPostgresTest", "com.bf.cashflow.CashbookPostgresTest"]},
    "order-cashflow": {"cashflow-service:orderCashflowPostgresTest": [
        "com.bf.cashflow.OrderCashflowPostgresTest"]},
    "inventory-receipts-recipe": {
        "inventory-service:postgresTest": ["com.bf.inventory.service.InventoryPostgresTest", "com.bf.inventory.service.ReceiptDrawerPostgresTest", "com.bf.inventory.service.InventoryActivityPostgresTest"],
        "auth-service:receiptApprovalPostgresTest": ["com.bf.auth.ReceiptApprovalPostgresTest"],
        "cashflow-service:receiptExpensePostgresTest": ["com.bf.cashflow.ReceiptExpensePostgresTest"],
        "recipe-service:postgresTest": ["com.bf.recipe.versioned.RecipePostgresMigrationTest",
                                         "com.bf.recipe.versioned.VersionedRecipeIntegrationTest"]},
    "catalog": {"catalog-service:evidencePostgresTest": ["com.bf.catalog.evidence.EvidencePostgresTest"]},
}
CASHBOOK_METHODS = {
    "receiptDrawerDeliveryAndReplayAfterClose",
    "receiptDrawerRejectsForeignAndNonCash",
    "shiftPolicyRequiresBothSettingsAndAuthorizedActor",
    "shiftPolicyIsBranchAndTenantScoped",
    "shiftPolicyRetryNeverRevertsLaterRevision",
    "shiftPolicyConcurrentFirstWritersHaveOneWinner",

    'attachmentFailureRollsBackManualMoneyAndSameIdentityCanRetry',
    'cashMovementInAnOpenShiftRequiresExplicitScopedShiftAndAffectsExpectedCash',
    'counterOpeningPinsBranchPolicyAndResumesAtConfirmedPhase',
    'manualReversalIsWholeOnceInTodaysDrawerWithoutChangingLockedStatement',
    'waiterSeesOnlyShiftAndLabelOfOpenActiveCounter',
    'independentPinApprovalLocksOriginalCountAfterSubstituteClose',
    'closeUsesPostedDrawerBlocksUnpaidAndLocksAgainstEdits',
    'categoriesDateFundAndPaginationUseHalfOpenPeriodWithoutLosingOverallBalances',
    'changedBranchCannotReplayOrDiscloseAnExistingOperation',
    'exactAndConcurrentRetryCreateOneImmutableBusinessEffect',
    'imageAndLedgerRowsAreAppendOnlyAndHaveNativeRls',
    'manualAndCommittedAutoMovementsHaveSeparateFundsAndExactBalances',
    'missingCategoryFractionalMoneyAndUnknownFieldsNeverCreateEntries',
    'newMovementCannotTargetClosedShiftButCommittedReplayStillSucceeds',
    'nonImageAndMismatchedContentTypeAreRejectedWithoutAnyPersistentEffect',
    'privateReceiptImageReturnsExactBytesOnlyToVerifiedScopedManagement',
    'rawHeadersUnsupportedRolesAndDuplicateScopeCannotAccessCashbook',
    'unsupportedFiltersFailAndEmptyWorkspaceUsesRealZeroBalances',
}

RECIPE_METHODS = {
    "productionRecipeRequiresYieldAndRejectsDirectAndIndirectCycles",
    "productionDepthAndFutureCyclesAreValidatedBeforePublish",
    "internalProductionReadUsesDedicatedCredentialAndTenant",
    "concurrentProductionPublishesCannotCommitAMutualCycle",
}


RECEIPT_METHODS = {'auth-service:receiptApprovalPostgresTest': {'com.bf.auth.ReceiptApprovalPostgresTest': ['shiftForceCloseNeedsOwnPinAndReasonAndCannotApproveVariance',
            'itemChangeNeedsIndependentRegisteredBranchPinAndLocksAfterThreeFailures',
            'shiftPinNeedsRegistrationSameBranchAndIndependentReviewer',
            'shiftOwnerRequiresOwnershipAndActiveBranch','shiftPinLocksAfterThreeCommittedFailuresAndExpires',
            'approverLookupRejectsForeignAndInactive',
                                                                                          'approverLookupMatchesGrantAuthority',
                                                                                          'approverLookupPagedMinimalResponseHasNoSecretsOrSideEffects',
                                                                                          'approverLookupRequiresScopeAndValidPagination',
                                                                                          'approverLookupRejectsBypassDatabaseRole']},
 'inventory-service:postgresTest': {'com.bf.inventory.service.InventoryActivityPostgresTest': ['ownerHistoryRetainsOnlyScopedSafeActivity','balanceHistoryUsesCommittedQuantitiesAndActor'],
 'com.bf.inventory.service.ReceiptDrawerPostgresTest': ['drawerSelectionAndRetryRemainBoundAfterClose','drawerIsolationAndMonotonicTransition','unallocatedCashOutboxBlocksDrawerAdmissionUntilDelivery'],
 'com.bf.inventory.service.InventoryPostgresTest': ['manualReceiptDraftDoesNotMutateStockAndConfirmationIsIdempotent',
                                                                                       'receiptImageAndBarcodeAreScopedAndRollbackDoesNotLeaveFiles',
                                                                                       'receiptWarningsRequireAcknowledgementAndScopedApprovalAboveFiftyPercent',
                                                                                       'staleQuoteAndCrossBranchReceiptCannotBeConfirmed',
                                                                                       'debtReceiptAndAdjustmentPreserveOriginalAndRevalueLaterReceipts',
                                                                                       'paidReceiptAdjustmentFailsBeforeChangingAnyStock',
                                                                                       'confirmedOutboxIsRetriedWithoutChangingEventIdentity']}}


def verify(root, suite, task, started):
    if suite not in TASKS or task not in TASKS[suite]:
        raise ValueError("Unknown suite/task combination")
    module, name = task.split(":")
    directory = Path(root) / module / "build/test-results" / name
    files = sorted(directory.glob("TEST-*.xml"))
    if not files:
        raise ValueError("Required XML missing")
    classes, methods, occurrences, total = set(), {}, {}, 0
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
            methods.setdefault(cls, set()).add(method)
            occurrences[(cls, method)] = occurrences.get((cls, method), 0) + 1
        total += len(cases)
    if classes != set(TASKS[suite][task]):
        raise ValueError("Required class missing")
    if task == "recipe-service:postgresTest" and not RECIPE_METHODS <= methods.get(
            "com.bf.recipe.versioned.VersionedRecipeIntegrationTest", set()):
        raise ValueError("Conditional Recipe methods missing")
    for cls, required in RECEIPT_METHODS.get(task, {}).items():
        if any(occurrences.get((cls, method), 0) != 1 for method in required):
            raise ValueError("Required receipt acceptance methods missing")
    if task == "order-service:tenantIsolationTest" and occurrences.get((
            "com.bf.order.persistence.VietQrOrderPostgresTest",
            "revokedCounterRequiresManagerReviewAtAnotherActivePos"), 0) != 1:
        raise ValueError("Required revoked POS credit acceptance missing or duplicated")
    if task == "order-service:tenantIsolationTest" and occurrences.get((
            "com.bf.order.persistence.OrderBusinessPostgresTest",
            "closingBlocksOnDraftAndSerializesLateCreatesPerBranch"), 0) != 1:
        raise ValueError("Required shift closing acceptance missing or duplicated")
    if task == "order-service:tenantIsolationTest" and occurrences.get((
            "com.bf.order.persistence.OrderBusinessPostgresTest",
            "itemApprovalIsScopedBoundExpiresAndCanOnlyCommitOnce"), 0) != 1:
        raise ValueError("Required sent item approval acceptance missing or duplicated")
    if task == "order-service:tenantIsolationTest" and occurrences.get((
            "com.bf.order.persistence.OrderBusinessPostgresTest",
            "cancellationReportReadsCommittedScopeAndHidesLegacyReasons"), 0) != 1:
        raise ValueError("Required cancellation report acceptance missing or duplicated")
    if task == "cashflow-service:orderPaymentPostgresTest":
        if any(occurrences.get(("com.bf.cashflow.CashbookPostgresTest", method), 0) != 1
               for method in CASHBOOK_METHODS):
            raise ValueError("Required cashbook acceptance methods missing or duplicated")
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
        print("Required PostgreSQL XML validation failed (missing/stale/incomplete/unsuccessful)", file=sys.stderr)
        return 1
    print(json.dumps(result, separators=(",", ":")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
