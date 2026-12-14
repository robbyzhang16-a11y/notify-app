package com.robbyzhang.notifyapp;

import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

final class Markdown {
    private static final Parser PARSER=Parser.builder().build();
    private static final HtmlRenderer HTML=HtmlRenderer.builder().escapeHtml(true).sanitizeUrls(true).build();
    static String page(String body) {
        return "<!doctype html><html><head><meta charset='UTF-8'><meta name='viewport' content='width=device-width, initial-scale=1'>"
          + "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'\">"
          + "<style>body{font-family:system-ui,sans-serif;color:#193932;background:#f2f7f5;padding:12px;line-height:1.6;overflow-wrap:anywhere}"
          + "h1,h2,h3{line-height:1.24}a{color:#09665c}pre{background:#e0ece6;padding:13px;overflow:auto;border-radius:8px}code{background:#e0ece6}blockquote{margin-left:0;padding-left:12px;border-left:3px solid #85a99a}img{display:none}</style></head><body>"
          +HTML.render(PARSER.parse(body))+"</body></html>";
    }
    static String preview(String body) {
        final StringBuilder s=new StringBuilder();
        PARSER.parse(body).accept(new AbstractVisitor(){
            @Override public void visit(Text t){s.append(t.getLiteral());}
            @Override public void visit(Code t){s.append(t.getLiteral());}
            @Override public void visit(FencedCodeBlock t){s.append(t.getLiteral()).append(' ');}
            @Override public void visit(SoftLineBreak t){s.append(' ');}
            @Override public void visit(HardLineBreak t){s.append(' ');}
            @Override public void visit(Paragraph t){visitChildren(t);s.append(' ');}
            @Override public void visit(Heading t){visitChildren(t);s.append(' ');}
        });
        String x=s.toString().trim().replaceAll("\\s+"," ");
        if(x.isEmpty())return "打开查看消息";
        return x.length()>140?x.substring(0,139)+"…":x;
    }
}
