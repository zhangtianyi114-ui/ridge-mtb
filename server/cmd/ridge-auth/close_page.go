package main

import (
	_ "embed"
	"io"
	"net/http"
	"strings"
)

//go:embed close_page.html
var closurePage string

func (a *authAPI) closePage(w http.ResponseWriter, r *http.Request) {
	nonce := opaque()
	h := w.Header()
	h.Set("Content-Type", "text/html; charset=utf-8")
	h.Set("Content-Security-Policy", "default-src 'none'; script-src 'nonce-"+nonce+"'; style-src 'nonce-"+nonce+"'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")
	h.Set("Referrer-Policy", "no-referrer")
	h.Set("X-Frame-Options", "DENY")
	h.Set("X-Robots-Tag", "noindex, nofollow")
	h.Set("Permissions-Policy", "camera=(), microphone=(), geolocation=()")
	_, _ = io.WriteString(w, strings.ReplaceAll(closurePage, "__NONCE__", nonce))
}
