package i18n

import (
	"os"
	"strings"
)

const (
	LangSystem = "SYSTEM"
	LangZhCN   = "ZH_CN"
	LangEn     = "EN"
)

// Normalize converts user/wire language codes into canonical values:
// "SYSTEM", "ZH_CN", or "EN". Unrecognized or empty values return "".
func Normalize(raw string) string {
	s := strings.ToLower(strings.TrimSpace(raw))
	s = strings.ReplaceAll(s, "-", "_")
	switch {
	case s == "":
		return ""
	case s == "system" || s == "auto" || s == "default":
		return LangSystem
	case s == "en" || strings.HasPrefix(s, "en_"):
		return LangEn
	case s == "zh" || strings.HasPrefix(s, "zh_"):
		return LangZhCN
	default:
		return ""
	}
}

// SystemLocale returns the current OS locale hint from standard POSIX env vars.
func SystemLocale() string {
	for _, k := range []string{"LC_ALL", "LC_MESSAGES", "LANG"} {
		if v := strings.TrimSpace(os.Getenv(k)); v != "" {
			return v
		}
	}
	return ""
}

// Resolve determines whether the effective language is English ("EN") or
// Simplified Chinese ("ZH_CN") given a configured language preference and system locale.
func Resolve(pref string, sysLocale string) string {
	switch Normalize(pref) {
	case LangEn:
		return LangEn
	case LangZhCN:
		return LangZhCN
	case LangSystem:
		loc := strings.ToLower(strings.TrimSpace(sysLocale))
		if strings.HasPrefix(loc, "zh") {
			return LangZhCN
		}
		if loc != "" && !strings.EqualFold(loc, "c") && !strings.HasPrefix(loc, "posix") {
			return LangEn
		}
		return LangZhCN
	default:
		return LangZhCN
	}
}

// IsEnglish reports whether the effective language for pref is English.
func IsEnglish(pref string) bool {
	return Resolve(pref, SystemLocale()) == LangEn
}

// T picks zh or en according to pref.
func T(pref, zh, en string) string {
	if IsEnglish(pref) {
		return en
	}
	return zh
}

// AcceptLanguageIsEnglish inspects an HTTP Accept-Language header and reports
// whether English is preferred over Chinese. Returns false if header is empty.
func AcceptLanguageIsEnglish(header string) bool {
	h := strings.ToLower(strings.TrimSpace(header))
	if h == "" {
		return false
	}
	for _, part := range strings.Split(h, ",") {
		tag := strings.TrimSpace(strings.SplitN(part, ";", 2)[0])
		if strings.HasPrefix(tag, "zh") {
			return false
		}
		if strings.HasPrefix(tag, "en") {
			return true
		}
	}
	return false
}
