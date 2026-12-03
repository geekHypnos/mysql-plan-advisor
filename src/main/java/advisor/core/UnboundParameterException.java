package advisor.core;

/** Safe to display: message includes neither SQL nor user-supplied values. */
public final class UnboundParameterException extends IllegalArgumentException {
    UnboundParameterException(){super("在线执行不接受未绑定参数 ?；可使用 inspect 离线诊断。");}
}
