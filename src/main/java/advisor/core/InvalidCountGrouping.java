package advisor.core;

/** Structural refusal, not an observed MySQL error. Only constant public messages. */
public final class InvalidCountGrouping extends IllegalArgumentException {
    private final String code;
    InvalidCountGrouping(boolean unbound){
        super(unbound?"COUNT 的限定名不是该查询块中的表名或别名，且分组序号指向聚合投影。":
                "分组序号指向 COUNT 聚合投影，不能作为分组键；不会提交原查询或改写。");
        code=unbound?"UNRESOLVED_COUNT_QUALIFIER":"AGGREGATE_GROUP_ORDINAL";
    }
    public String code(){return code;}
}
