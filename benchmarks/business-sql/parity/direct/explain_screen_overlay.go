// Test-only overlay in the pinned advisor package. Exposes intermediate warnings,
// which the upstream EXP.000 renderer does not emit as separate diagnostic IDs.
package advisor

import (
	"github.com/XiaoMi/soar/common"
	"github.com/XiaoMi/soar/database"
)

func ParityScreen(e *database.ExplainInfo, selects, accesses []string, rows int, filtered float64) map[string][]string {
	common.Config.ExplainWarnSelectType = selects
	common.Config.ExplainWarnAccessType = accesses
	common.Config.ExplainMaxRows = rows
	common.Config.ExplainMaxFiltered = filtered
	tablesSuggests = make(map[string][]string)
	checkExplainSelectType(e)
	checkExplainAccessType(e)
	checkExplainRef(e)
	checkExplainRows(e)
	checkExplainFiltered(e)
	return tablesSuggests
}
