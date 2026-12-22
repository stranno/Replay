package replay.app;

import java.util.*;

/** Small strict JSON reader for a bounded, versioned wire format.
 * Unlike Android's JSONTokener, rejects duplicate keys, comments, unquoted
 * strings, trailing data and nonstandard numbers. Nesting and node count bounded.
 */
final class CatalogJson {
    private final String s;
    private int pos,nodes;
    private CatalogJson(String s){this.s=s;}
    static Object parse(String s){
        CatalogJson p=new CatalogJson(s);
        Object result=p.value(0);p.ws();
        if(p.pos!=s.length())throw p.bad();
        return result;
    }
    private IllegalArgumentException bad(){return new IllegalArgumentException("Invalid catalog JSON");}
    private void ws(){while(pos<s.length()&&" \t\r\n".indexOf(s.charAt(pos))>=0)pos++;}
    private boolean eat(char c){ws();if(pos<s.length()&&s.charAt(pos)==c){pos++;return true;}return false;}
    private void need(char c){if(!eat(c))throw bad();}
    private Object value(int depth){
        if(depth>16||++nodes>100000)throw bad();
        ws();if(pos==s.length())throw bad();
        char c=s.charAt(pos);
        if(c=='{'){
            pos++;Map<String,Object> out=new LinkedHashMap<>();
            if(eat('}'))return out;
            do{String k=string();need(':');if(out.containsKey(k))throw bad();out.put(k,value(depth+1));}while(eat(','));
            need('}');return out;
        }
        if(c=='['){
            pos++;List<Object> out=new ArrayList<>();
            if(eat(']'))return out;
            do{out.add(value(depth+1));}while(eat(','));
            need(']');return out;
        }
        if(c=='"')return string();
        if(s.startsWith("true",pos)){pos+=4;return Boolean.TRUE;}
        if(s.startsWith("false",pos)){pos+=5;return Boolean.FALSE;}
        if(s.startsWith("null",pos)){pos+=4;return null;}
        int start=pos;
        if(c=='-')pos++;
        if(pos>=s.length())throw bad();
        if(s.charAt(pos)=='0')pos++;
        else{
            if(s.charAt(pos)<'1'||s.charAt(pos)>'9')throw bad();
            while(digit())pos++;
        }
        // v1 defines integer metadata quantities; reject fractional/scientific numbers.
        try{return Long.valueOf(s.substring(start,pos));}catch(Exception e){throw bad();}
    }
    private boolean digit(){return pos<s.length()&&s.charAt(pos)>='0'&&s.charAt(pos)<='9';}
    private String string(){
        need('"');StringBuilder out=new StringBuilder();
        while(pos<s.length()){
            char c=s.charAt(pos++);
            if(c=='"'){
                // Reject isolated UTF-16 surrogates, including escaped ones.
                for(int i=0;i<out.length();i++){
                    char x=out.charAt(i);
                    if(Character.isHighSurrogate(x)){if(++i>=out.length()||!Character.isLowSurrogate(out.charAt(i)))throw bad();}
                    else if(Character.isLowSurrogate(x))throw bad();
                }
                return out.toString();
            }
            if(c<32)throw bad();
            if(c!='\\'){out.append(c);continue;}
            if(pos>=s.length())throw bad();
            switch(s.charAt(pos++)){
                case '"':out.append('"');break;
                case '\\':out.append('\\');break;
                case '/':out.append('/');break;
                case 'b':out.append('\b');break;
                case 'f':out.append('\f');break;
                case 'n':out.append('\n');break;
                case 'r':out.append('\r');break;
                case 't':out.append('\t');break;
                case 'u':
                    if(pos+4>s.length())throw bad();
                    int code=0;
                    for(int i=0;i<4;i++){char h=s.charAt(pos++);int v=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;if(v<0)throw bad();code=(code<<4)|v;}
                    out.append((char)code);break;
                default:throw bad();
            }
        }
        throw bad();
    }
}
