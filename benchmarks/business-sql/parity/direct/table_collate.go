// Compare the direct checker rather than the differently wired CLI registry entry.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/common"
	"os"
)

func main() {
	common.Config.AllowCollates = []string{" Utf8Mb4_Bin "}
	enc := json.NewEncoder(os.Stdout)
	for _, sql := range []string{
		"CREATE DATABASE db COLLATE 'latin1_bin'",
		"CREATE DATABASE db COLLATE 'utf8mb4_bin'",
		"CREATE DATABASE db COLLATE = \"latin1_bin\"",
		"CREATE DATABASE db DEFAULT COLLATE latin1_bin",
		"CREATE DATABASE db DEFAULT CHARACTER SET utf8mb4",
		"CREATE DATABASE db /*!40100 DEFAULT COLLATE latin1_bin */",
		"CREATE TABLE t(c int) DEFAULT COLLATE latin1_bin",
		"CREATE TABLE t(c VARCHAR(10) COLLATE latin1_bin)",
		"ALTER TABLE t DEFAULT COLLATE=utf8mb4_bin",
		"ALTER TABLE t DEFAULT COLLATE=latin1_bin",
	} {
		q, err := advisor.NewQuery4Audit(sql)
		if err != nil {
			panic(err)
		}
		r := q.RuleTableCollateCheck()
		if err := enc.Encode(map[string]string{"sql": sql, "code": r.Item, "allowed": common.Config.AllowCollates[0]}); err != nil {
			panic(err)
		}
	}
}
