// Oracle for P16: call the pinned conflict merger on every subset of its rule IDs.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"os"
	"sort"
)

func main() {
	ids := []string{"KWR.001", "ERR.000", "SUB.001", "ARG.005", "JOI.006", "SUB.004", "KEY.007", "KEY.002", "JOI.002", "JOI.008", "JOI.007"}
	out := json.NewEncoder(os.Stdout)
	for mask := 0; mask < 1<<len(ids); mask++ {
		active := map[string]advisor.Rule{}
		for i, id := range ids {
			if mask&(1<<i) != 0 {
				active[id] = advisor.HeuristicRules[id]
			}
		}
		kept := []string{}
		for id := range advisor.MergeConflictHeuristicRules(active) {
			kept = append(kept, id)
		}
		sort.Strings(kept)
		if err := out.Encode(kept); err != nil {
			panic(err)
		}
	}
}
