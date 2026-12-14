package com.robbyzhang.notifyapp;

import java.io.*;
import java.net.*;
import java.util.Set;
import javax.net.ssl.SSLException;

final class UpdateDiagnostics {
    static final class Problem extends IOException {
        Problem(String message){super(message);}
    }

    static String http(String stage,int code){
        return stage+"失败：HTTP "+code+(code==404?"，GitHub 上找不到此更新文件":"");
    }

    static String format(String stage,Exception error){
        String reason=null;
        for(Throwable cause=error;cause!=null;cause=cause.getCause()){
            if(cause instanceof Problem){reason=cause.getMessage();break;}
            if(cause instanceof UnknownHostException){reason="无法解析 GitHub 下载域名（DNS）";break;}
            if(cause instanceof SocketTimeoutException){reason="连接或读取超时";break;}
            if(cause instanceof ConnectException){reason="无法连接 GitHub 下载服务器";break;}
            if(cause instanceof SSLException){reason="HTTPS 握手或证书校验失败";break;}
            if(cause instanceof SecurityException){reason="安卓未授权此操作";break;}
            if(cause instanceof FileNotFoundException){reason="无法打开本地安装包文件";break;}
        }
        if(reason==null && error instanceof IOException){
            // These are fixed errors emitted by our own network code, not URLs or response text.
            String message=error.getMessage();
            if("重定向过多".equals(message) || "不受信任的地址".equals(message)
                    || "响应超出大小限制".equals(message))reason=message;
            else if("准备下载".equals(stage))reason="无法创建临时文件，请检查手机存储空间";
            else if("下载 APK".equals(stage))reason="下载或写入临时文件中断";
        }
        if(reason==null)reason=error.getClass().getSimpleName();
        return stage+"失败："+reason;
    }

    static void requirePackage(boolean parsed,String actualPackage,String expectedPackage,long actualCode,
            long expectedCode,Set<String> incomingSigners,Set<String> installedSigners)throws Problem {
        if(!parsed)throw new Problem("安卓无法解析 APK");
        if(!expectedPackage.equals(actualPackage))throw new Problem("APK 与已安装 App 的包名不一致");
        if(actualCode!=expectedCode)throw new Problem("APK 版本号与发布清单不一致");
        if(installedSigners.isEmpty()||!installedSigners.equals(incomingSigners))
            throw new Problem("APK 签名与已安装 App 的签名不一致");
    }
}
