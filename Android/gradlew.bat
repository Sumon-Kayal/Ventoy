@echo off
setlocal EnableExtensions DisableDelayedExpansion
set "APP_HOME=%~dp0"
set "JAVA_EXE=java.exe"
if defined JAVA_HOME (
    set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
    if not exist "%JAVA_HOME%\bin\java.exe" (
        echo JAVA_HOME does not point to a valid Java installation. 1>&2
        exit /b 1
    )
)
set "WRAPPER_JAR=%APP_HOME%gradle\wrapper\gradle-wrapper.jar"
if not exist "%WRAPPER_JAR%" (
    echo Missing Gradle wrapper JAR. Generate it using trusted Gradle 8.13. 1>&2
    exit /b 1
)
"%JAVA_EXE%" -classpath "%WRAPPER_JAR%" org.gradle.wrapper.GradleWrapperMain %*
exit /b %ERRORLEVEL%
