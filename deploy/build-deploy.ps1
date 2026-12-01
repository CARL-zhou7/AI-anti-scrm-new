<#
    打包「前端/小程序 + 后端在同一个 Jar」的部署产物。

    两种目标：
      -Target h5   把微信小程序编译成 H5（uni build -p h5），打进 Jar 的 static/
                   微信开发者工具/浏览器打开 http://服务器:18088 就是小程序界面（默认）
      -Target web  把 frontend（网页端 Vue 项目）打进 Jar 的 static/

    两种模式都会在临时副本里：
      1. 新增 StaticSpaConfig（把 static/ 作为站点根，未知路径回退 index.html）；
      2. 在 SecurityConfig 放行非 /anti.scam/** 的静态页面；
      3. 关闭 Spring Boot 默认静态映射，用 JDK 21 执行 mvn package。

    仓库源码不会被改动，补丁只作用在 .tools\pkg\backend 副本里。

    用法：
      powershell -ExecutionPolicy Bypass -File deploy\build-deploy.ps1
      powershell -ExecutionPolicy Bypass -File deploy\build-deploy.ps1 -Target web
      powershell -ExecutionPolicy Bypass -File deploy\build-deploy.ps1 -SkipFrontendBuild
#>
param(
    [ValidateSet('h5', 'web')]
    [string]$Target = 'h5',
    [string]$JavaHome = 'C:\Users\lenovo\.jdks\corretto-21.0.8',
    [string]$Maven = 'E:\maven\apache-maven-3.9.11\bin\mvn.cmd',
    [switch]$SkipFrontendBuild
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot          # D:\AI-anti-scam
$work = Join-Path $root '.tools\pkg\backend'
$out = Join-Path $PSScriptRoot 'out'
$utf8 = New-Object System.Text.UTF8Encoding($false)

Write-Host "[1/5] 检查 JDK 21 / Maven / Node"
if (-not (Test-Path (Join-Path $JavaHome 'bin\java.exe'))) { throw "找不到 JDK 21：$JavaHome" }
if (-not (Test-Path $Maven)) { throw "找不到 Maven：$Maven" }
$env:JAVA_HOME = $JavaHome

if ($Target -eq 'h5') {
    $dist = Join-Path $root 'miniprogram\dist\build\h5'
    if (-not $SkipFrontendBuild) {
        Write-Host "[2/5] 编译小程序 H5 版"
        Push-Location (Join-Path $root 'miniprogram')
        try {
            & npx.cmd uni build -p h5 --mode production
            if ($LASTEXITCODE -ne 0) { throw '小程序 H5 编译失败' }
        }
        finally { Pop-Location }
    }
    if (-not (Test-Path (Join-Path $dist 'index.html'))) { throw "缺少 $dist，请先编译小程序 H5" }
}
else {
    $dist = Join-Path $root 'frontend\dist'
    if (-not $SkipFrontendBuild) {
        Write-Host "[2/5] 构建网页端"
        Push-Location (Join-Path $root 'frontend')
        try {
            & npm.cmd run build
            if ($LASTEXITCODE -ne 0) { throw '网页端构建失败' }
        }
        finally { Pop-Location }
    }
    if (-not (Test-Path (Join-Path $dist 'index.html'))) { throw '缺少 frontend\dist，请先构建网页端' }
}

Write-Host "[3/5] 复制后端源码到临时副本"
if (Test-Path $work) { Remove-Item $work -Recurse -Force }
New-Item -ItemType Directory -Force -Path $work | Out-Null
Copy-Item (Join-Path $root 'backend\pom.xml') $work
Copy-Item (Join-Path $root 'backend\src') $work -Recurse
New-Item -ItemType Directory -Force -Path (Join-Path $work 'src\main\resources\static') | Out-Null
Copy-Item (Join-Path $dist '*') (Join-Path $work 'src\main\resources\static') -Recurse -Force

Write-Host "[4/5] 打补丁（仅临时副本）"
$spa = @"
package com.aiscam.antiscam.config;

import java.io.IOException;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * Deployment-only addition: serves the bundled front end from classpath:/static/
 * and falls back to index.html for client-side routes. /anti.scam/** keeps its normal handling.
 */
@Configuration
public class StaticSpaConfig implements WebMvcConfigurer {
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/**")
                .addResourceLocations("classpath:/static/")
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
                    @Override
                    protected Resource getResource(String resourcePath, Resource location) throws IOException {
                        if (resourcePath.startsWith("anti.scam")) {
                            return null;
                        }
                        Resource requested = location.createRelative(resourcePath);
                        if (requested.exists() && requested.isReadable()) {
                            return requested;
                        }
                        Resource index = location.createRelative("index.html");
                        return index.exists() && index.isReadable() ? index : null;
                    }
                });
    }
}
"@
[IO.File]::WriteAllText((Join-Path $work 'src\main\java\com\aiscam\antiscam\config\StaticSpaConfig.java'),
    ($spa -replace "`r`n", "`n"), $utf8)

$secPath = Join-Path $work 'src\main\java\com\aiscam\antiscam\config\SecurityConfig.java'
$sec = [IO.File]::ReadAllText($secPath, $utf8)
$marker = "                        .anyRequest().authenticated())"
if (-not $sec.Contains($marker)) { throw 'SecurityConfig 结构变了，请手动检查 .anyRequest() 那一行' }
$ins = @"
                        // Deployment-only: the bundled front end and static assets are public; API rules above are unchanged.
                        .requestMatchers(new org.springframework.security.web.util.matcher.NegatedRequestMatcher(
                                new org.springframework.security.web.util.matcher.AntPathRequestMatcher("/anti.scam/**"))).permitAll()
                        .anyRequest().authenticated())
"@
[IO.File]::WriteAllText($secPath, $sec.Replace($marker, ($ins -replace "`r`n", "`n")), $utf8)

$ymlPath = Join-Path $work 'src\main\resources\application.yml'
$yml = ([IO.File]::ReadAllText($ymlPath, $utf8)) -replace "`r`n", "`n"
$patched = $yml.Replace("spring:`n  profiles:", "spring:`n  web:`n    resources:`n      add-mappings: false`n  profiles:")
if ($patched -eq $yml) { throw 'application.yml 结构变了，找不到 spring: + profiles: 组合' }
[IO.File]::WriteAllText($ymlPath, $patched, $utf8)

Write-Host "[5/5] Maven 打包（$Target）"
& $Maven -B -ntp -f (Join-Path $work 'pom.xml') -DskipTests clean package
if ($LASTEXITCODE -ne 0) { throw 'Maven 打包失败' }

New-Item -ItemType Directory -Force -Path $out | Out-Null
$jar = Get-ChildItem (Join-Path $work 'target\anti-scam-backend-*.jar') |
    Where-Object { $_.Name -notlike '*.original' } | Select-Object -First 1
Copy-Item $jar.FullName (Join-Path $out 'app.jar') -Force

$size = [math]::Round((Get-Item (Join-Path $out 'app.jar')).Length / 1MB, 1)
Write-Host ""
Write-Host "完成：$out\app.jar ($size MB，目标：$Target)" -ForegroundColor Green
Write-Host "上传：pscp -pw <密码> `"$out\app.jar`" test202611@47.104.161.228:/home/test202611/anti-scam/app.jar"
Write-Host "重启：sudo systemctl restart anti-scam"
