// Direct GRP.001 after IndexAdvise has collected the predicates and grouping keys.
// A disabled no-environment pass is not a claim about CLI default dispatch.
package main

import (
	"encoding/json"
	"github.com/XiaoMi/soar/advisor"
	"github.com/XiaoMi/soar/common"
	"github.com/XiaoMi/soar/database"
	"github.com/XiaoMi/soar/env"
	"os"
)

func main() {
	for _, sql := range []string{
		"select f.film_id from film f where f.film_id=1 group by f.film_id",
		"select f.film_id from film f where f.film_id=1 group by f.release_year",
		"select f.film_id from film f where f.film_id in (1) group by f.film_id",
		"select f.film_id from film f where f.film_id in (1,2) group by f.film_id",
		"select f.film_id from film f where f.film_id>1 group by f.film_id",
		"select f.film_id from film f where f.film_id between 1 and 1 group by f.film_id",
		"select f.film_id from film f where f.film_id <=> 1 group by f.film_id",
		"select f.film_id from film f where f.film_id is null group by f.film_id",
		"select f.film_id from film f where f.film_id=1 or f.release_year=2006 group by f.film_id",
		"select f.film_id from film f join film g on f.film_id=g.film_id where f.film_id=1 group by g.film_id",
	} {
		q, e := advisor.NewQuery4Audit(sql)
		if e != nil {
			panic(e)
		}
		c := database.Connector{}
		common.Config.OnlineDSN.Disable = true
		common.Config.TestDSN.Disable = false
		a, e := advisor.NewAdvisor(env.NewVirtualEnv(&c), c, *q)
		common.Config.TestDSN.Disable = true
		if e != nil {
			panic(e)
		}
		a.IndexAdvise()
		r := a.RuleGroupByConst()
		if e := json.NewEncoder(os.Stdout).Encode(map[string]string{"sql": sql, "code": r.Item}); e != nil {
			panic(e)
		}
	}
}
