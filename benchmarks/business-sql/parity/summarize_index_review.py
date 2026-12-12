"""Extract only allowlisted observations from the synthetic SoarParityIT public report."""
import json
import sys
from pathlib import Path


def summary(version, data):
    if version not in ("8.0.20", "8.0.44"):
        raise ValueError("unknown fixture")
    page = data["schemaIndexReview"]
    table, = page["tables"]
    replacement, = page["proposedReplacements"]
    overlap, = table["overlaps"]
    drop = page["dropPreview"]
    expected_steps = ["REVIEW_ADD_PREVIEW", "CONFIRM_INSTALLED_DEFINITION",
                      "RECHECK_DEPENDENCIES_AND_WORKLOAD", "REQUEST_SEPARATE_DROP_PREVIEW"]
    if not (page["reasonCode"] == "PAGE_INSPECTED" and page["executedDdl"] is False
            and overlap["kind"] == "LEFT_PREFIX" and table["upstreamDisplayCode"] == "IDX.001"
            and drop["reasonCode"] == "REVIEWED_INSTALLED_COVER" and drop["executed"] is False
            and replacement["reasonCode"] == "REPLACEMENT_NOT_INSTALLED" and replacement["executed"] is False
            and replacement["oldIndex"] == drop["oldIndex"] == "idx_a"
            and replacement["steps"] == expected_steps and "ddlPreview" not in replacement
            and replacement["addEvidencePath"] == "$.items[3].catalogIndexAdvice.tables[0].actions[0]"
            and data["items"][3]["catalogIndexAdvice"]["tables"][0]["actions"][0]["reasonCode"] == "CATALOG_CHECKED"):
        raise ValueError("unexpected index observations")
    return dict(mysql=version, existing=drop["reasonCode"], proposed=replacement["reasonCode"],
                addEvidencePath=replacement["addEvidencePath"], steps=expected_steps, executedDdl=False)


if __name__ == "__main__":
    print(json.dumps(summary(sys.argv[1], json.loads(Path(sys.argv[2]).read_text())), indent=2))
