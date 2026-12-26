export JAVA_HOME="/sata/data/edaapk/jdk/current"
export ANDROID_HOME="/sata/data/edaapk/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="/sata/data/edaapk/.gradle-home"

_edaapk_prepend_path() {
    case ":${PATH}:" in
        *":$1:"*) ;;
        *) export PATH="$1${PATH:+:$PATH}" ;;
    esac
}

_edaapk_prepend_path "$ANDROID_HOME/cmdline-tools/latest/bin"
_edaapk_prepend_path "$ANDROID_HOME/platform-tools"
_edaapk_prepend_path "/sata/data/edaapk/tools/gradle-current/bin"
_edaapk_prepend_path "$JAVA_HOME/bin"
unset -f _edaapk_prepend_path
