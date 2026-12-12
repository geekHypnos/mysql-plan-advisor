package advisor.mysql;

import org.junit.jupiter.api.Test;

/** Pin the patch; no fallback to latest or to the 8.0 control servers. */
class CompatibilityIT {
    static final String PATCH="8.4.4";
    @Test void sqlPlansVerificationAndCommands()throws Exception{
        new VerifyReleaseIT().packagedCommands(PATCH);
    }
    @Test void comparisonPermissionsCountersAndDeadlines()throws Exception{
        new AutoOptimizeIT().packagedAutomatic(PATCH);
    }
}
