package org.jsparser;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;

/** A data grammar, not a JavaScript evaluator: one literal export, no calls, names-as-values or spreads. */
final class LiteralConfiguration {
    private final String text;private int cursor;
    private LiteralConfiguration(String text){this.text=text;}
    static JsonNode read(String text) {
        try {
            LiteralConfiguration p=new LiteralConfiguration(text);p.space();
            if(p.take("export")){p.word("default");}else {p.word("module");p.word(".");p.word("exports");p.word("=");}
            JsonNode value=p.value(0);p.take(";");p.space();return p.cursor==text.length()&&value.isObject()?value:null;
        }catch(IllegalArgumentException failure){return null;}
    }
    private void space(){while(cursor<text.length()){if(Character.isWhitespace(text.charAt(cursor))){cursor++;continue;}if(text.startsWith("//",cursor)){int end=text.indexOf('\n',cursor+2);cursor=end<0?text.length():end;continue;}if(text.startsWith("/*",cursor)){int end=text.indexOf("*/",cursor+2);if(end<0)throw new IllegalArgumentException();cursor=end+2;continue;}break;}}
    private boolean take(String token){space();int end=cursor+token.length();if(text.startsWith(token,cursor)&&(!Character.isLetter(token.charAt(token.length()-1))||end==text.length()||!Character.isJavaIdentifierPart(text.charAt(end)))){cursor=end;return true;}return false;}
    private void word(String token){if(!take(token))throw new IllegalArgumentException();}
    private String key(){space();if(cursor>=text.length())throw new IllegalArgumentException();char c=text.charAt(cursor);if(c=='\''||c=='"')return string();int start=cursor;while(cursor<text.length()&&(Character.isLetterOrDigit(text.charAt(cursor))||text.charAt(cursor)=='_'||text.charAt(cursor)=='$'))cursor++;if(start==cursor)throw new IllegalArgumentException();return text.substring(start,cursor);}
    private String string(){space();char quote=text.charAt(cursor++);StringBuilder out=new StringBuilder();while(cursor<text.length()){char c=text.charAt(cursor++);if(c==quote)return out.toString();if(c=='\\'){if(cursor==text.length())throw new IllegalArgumentException();char escaped=text.charAt(cursor++);if(escaped!=quote&&escaped!='\\'&&escaped!='/')throw new IllegalArgumentException();out.append(escaped);}else {if(c=='\n'||c=='\r')throw new IllegalArgumentException();out.append(c);}}throw new IllegalArgumentException();}
    private JsonNode value(int depth){if(depth>20)throw new IllegalArgumentException();space();if(cursor>=text.length())throw new IllegalArgumentException();char c=text.charAt(cursor);if(c=='\''||c=='"')return Json.node(string());if(take("{")){ObjectNode object=Json.obj();if(take("}"))return object;do{String key=key();if(object.has(key))throw new IllegalArgumentException();word(":");object.set(key,value(depth+1));if(take("}"))return object;word(",");}while(!take("}"));return object;}if(take("[")){ArrayNode array=Json.arr();if(take("]"))return array;do{array.add(value(depth+1));if(take("]"))return array;word(",");}while(!take("]"));return array;}if(take("true"))return Json.node(true);if(take("false"))return Json.node(false);throw new IllegalArgumentException();}
}
