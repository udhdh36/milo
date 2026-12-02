package i18n

import "testing"

func TestNormalizeAndResolve(t *testing.T) {
	cases := []struct {
		in   string
		want string
	}{
		{"", ""},
		{"ZH_CN", LangZhCN},
		{"zh-Hans-CN", LangZhCN},
		{"zh", LangZhCN},
		{"en", LangEn},
		{"en-US", LangEn},
		{"EN", LangEn},
		{"system", LangSystem},
		{"AUTO", LangSystem},
		{"invalid", ""},
	}
	for _, tc := range cases {
		if got := Normalize(tc.in); got != tc.want {
			t.Fatalf("Normalize(%q) = %q, want %q", tc.in, got, tc.want)
		}
	}

	if got := Resolve(LangEn, "zh_CN.UTF-8"); got != LangEn {
		t.Fatalf("expected EN override, got %q", got)
	}
	if got := Resolve(LangZhCN, "en_US.UTF-8"); got != LangZhCN {
		t.Fatalf("expected ZH_CN override, got %q", got)
	}
	if got := Resolve(LangSystem, "en_US.UTF-8"); got != LangEn {
		t.Fatalf("expected SYSTEM+en_US -> EN, got %q", got)
	}
	if got := Resolve(LangSystem, "zh_CN.UTF-8"); got != LangZhCN {
		t.Fatalf("expected SYSTEM+zh_CN -> ZH_CN, got %q", got)
	}
	if got := Resolve("", "en_US.UTF-8"); got != LangZhCN {
		t.Fatalf("expected empty pref fallback -> ZH_CN for backwards compatibility, got %q", got)
	}
	if got := T(LangEn, "你好", "Hello"); got != "Hello" {
		t.Fatalf("expected English string, got %q", got)
	}
	if got := T(LangZhCN, "你好", "Hello"); got != "你好" {
		t.Fatalf("expected Chinese string, got %q", got)
	}
}

func TestAcceptLanguageIsEnglish(t *testing.T) {
	if !AcceptLanguageIsEnglish("en-US,en;q=0.9,zh-CN;q=0.8") {
		t.Fatalf("expected English preferred")
	}
	if AcceptLanguageIsEnglish("zh-CN,zh;q=0.9,en;q=0.8") {
		t.Fatalf("expected Chinese preferred")
	}
	if AcceptLanguageIsEnglish("") {
		t.Fatalf("expected empty header -> false")
	}
}
