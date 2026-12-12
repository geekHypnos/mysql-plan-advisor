package advisor.cli;

class CoverageReplay {
    static String[] part(String col,String prefix,String visible){return new String[]{"ix",col,prefix,"A",visible};}
    static void check(String name,String filter,String[]... parts)throws Exception{
        WidthReplay.run(name,"Dynamic","16384","varbinary",20,20,3,"SELECT * FROM t WHERE "+filter,parts);
    }
    public static void main(String[] args)throws Exception{
        String two="k='a' AND z=2",one="k='a'";
        var k=part("k",null,"YES");var z=part("z",null,"YES");
        check("exact",two,k,z);check("leftPrefix",one,k,z);check("reverse",two,z,k);
        check("shortPrefix",one,part("k","10","YES"));check("invisible",one,part("k",null,"NO"));
        check("repeat","k='a' AND k='a' AND z=2");check("noCatalogCover",two);
        WidthReplay.run("twoAliases","Dynamic","16384","varbinary",20,20,3,
            "SELECT * FROM t a JOIN t b ON a.k=b.k WHERE a.k='a' AND b.k='b'",new String[0][]);
    }
}
