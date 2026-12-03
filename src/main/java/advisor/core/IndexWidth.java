package advisor.core;

/** Declared maximum key payload, not EXPLAIN key_len or the on-disk size of an index. */
record IndexWidth(long bytes,int bytesPerPrefixUnit,long sampleBytes) {
    private IndexWidth(long bytes,int bytesPerPrefixUnit){this(bytes,bytesPerPrefixUnit,bytes);}
    static boolean packedLabel(String type){return "enum".equals(type) || "set".equals(type);}
    static boolean packed(String type){return packedLabel(type) || "bit".equals(type);}
    static final IndexWidth UNKNOWN=new IndexWidth(0,0);
    private static long number(String value){try{return Long.parseLong(value);}catch(NumberFormatException e){return -1;}}
    static IndexWidth of(String type,String chars,String octets,String precision,String scale,String fractional,String charsetWidth,String declaration){
        if(type==null)return UNKNOWN;
        return switch(type){
            case "char","varchar","binary","varbinary" -> {
                long n=number(chars),b=number(octets);
                boolean binary=type.endsWith("binary");
                yield n>0 && b>=n && b%n==0 && b/n<=(binary?1:4)?new IndexWidth(b,(int)(b/n)):UNKNOWN;
            }
            case "tinyblob","blob","mediumblob","longblob","tinytext","text","mediumtext","longtext" -> {
                long b=number(octets),unit=type.endsWith("blob")?1:number(charsetWidth);
                yield b>0 && unit>=1 && unit<=4?new IndexWidth(b,(int)unit):UNKNOWN;
            }
            case "tinyint","year" -> fixed(1);
            case "smallint" -> fixed(2);
            case "mediumint","date" -> fixed(3);
            case "int","float" -> fixed(4);
            case "bigint","double" -> fixed(8);
            case "datetime","timestamp","time" -> {
                long f=number(fractional);
                yield f<0 || f>6?UNKNOWN:fixed((type.equals("datetime")?5:type.equals("timestamp")?4:3)+(f+1)/2);
            }
            case "bit" -> {
                if(declaration==null || !declaration.matches("bit\\([1-9][0-9]?\\)"))yield UNKNOWN;
                long bits=number(declaration.substring(4,declaration.length()-1));
                yield bits<=64?fixed((bits+7)/8):UNKNOWN;
            }
            case "enum","set" -> {
                boolean set=type.equals("set");
                int n=memberCount(type,declaration,set?64:65535);
                if(n==0)yield UNKNOWN;
                int bytes=set?(n>32?8:(n+7)/8):(n>255?2:1);
                long labelBytes=number(octets);
                yield new IndexWidth(bytes,0,labelBytes<0?0:Math.max(bytes,labelBytes));
            }
            case "decimal" -> {
                long p=number(precision),s=number(scale);
                yield p<1 || p>65 || s<0 || s>30 || s>p?UNKNOWN:fixed(decimalBytes(p-s)+decimalBytes(s));
            }
            default -> UNKNOWN;
        };
    }
    // Scan the server's quoted COLUMN_TYPE without materializing individual labels.
    // Unknown encodings (e.g. a hex label) must not silently undercount key bytes.
    private static int memberCount(String type,String declaration,int max){
        if(declaration==null || !declaration.startsWith(type+"("))return 0;
        int pos=type.length()+1, end=declaration.length(), count=0;
        while(pos<end && declaration.charAt(pos++)=='\'' && ++count<=max){
            boolean closed=false;
            while(pos<end){
                char ch=declaration.charAt(pos++);
                if(ch=='\\' && pos<end){pos++;continue;}
                if(ch!='\'')continue;
                if(pos<end && declaration.charAt(pos)=='\''){pos++;continue;}
                closed=true;break;
            }
            if(!closed || pos>=end)return 0;
            char sep=declaration.charAt(pos++);
            if(sep==')')return pos==end?count:0;
            if(sep!=',')return 0;
        }
        return 0;
    }
    private static IndexWidth fixed(long n){return new IndexWidth(n,0);}
    private static long decimalBytes(long digits){
        long remainder=digits%9;
        return 4*(digits/9)+(remainder+1)/2; // up to two leftover digits per byte
    }
}
