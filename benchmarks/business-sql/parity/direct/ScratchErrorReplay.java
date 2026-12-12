package advisor.cli;

class ScratchErrorReplay {
    public static void main(String[] args){
        for(String error:args)System.out.println(ScratchDdl.observation(1,error,1));
    }
}
