// Cloudflare Worker。GITHUB_TOKEN(このリポジトリのIssues書き込みだけの権限)はWorkerの秘密変数に入れる。
// 公開時はCloudflare側で回数制限(Rate limiting rules)を必ず設定する。
export default {
  async fetch(req, env) {
    if (req.method !== "POST") return new Response("POST only", { status: 405 });
    const raw = await req.text();
    if (raw.length > 12000) return new Response("too large", { status: 413 });
    let d;
    try { d = JSON.parse(raw); } catch { return new Response("bad json", { status: 400 }); }
    const title = String(d.title || "").slice(0, 150).trim();
    const body = String(d.body || "").slice(0, 8000).replace(/@/g, "@\u200b").trim();
    if (!title || !body) return new Response("empty", { status: 400 });
    const r = await fetch("https://api.github.com/repos/mahirugame/auralis/issues", {
      method: "POST",
      headers: { Authorization: `Bearer ${env.GITHUB_TOKEN}`, Accept: "application/vnd.github+json", "User-Agent": "auralis-feedback" },
      body: JSON.stringify({ title, body, labels: ["app-feedback"] })
    });
    return new Response(r.ok ? "ok" : "github error", { status: r.ok ? 201 : 502 });
  }
};
