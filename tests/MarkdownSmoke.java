package com.robbyzhang.notifyapp;
final class MarkdownSmoke {
    public static void main(String[] args) {
        String html=Markdown.page("# Title\n\n**bold**\n\n- Item\n\n```js\nlet n=1;\n```\n\n<script>alert(1)</script>\n\n[X](javascript:alert(1))");
        if(!html.contains("<h1>Title</h1>") || !html.contains("<strong>bold</strong>") || !html.contains("<li>Item</li>")
           || !html.contains("<code class=\"language-js\">") || html.contains("<script>") || html.contains("href=\"javascript:"))
            throw new AssertionError(html);
        if(!"标题 第一步".equals(Markdown.preview("# 标题\n\n**第一步**")))throw new AssertionError("preview");
        System.out.println("Markdown render, preview and HTML/link safety smoke test passed.");
    }
}
