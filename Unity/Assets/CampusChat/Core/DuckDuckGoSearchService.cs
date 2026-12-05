using System;
using System.Collections.Generic;
using System.Net;
using System.Net.Http;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public sealed class DuckDuckGoSearchService : IWebSearchService
    {
        readonly SharedHttpTransport transport;
        public DuckDuckGoSearchService(SharedHttpTransport transport) { this.transport = transport; }
        public async Task<JToken> SearchAsync(string query,CancellationToken ct)
        {
            if(string.IsNullOrWhiteSpace(query) || query.Length > 300) throw new ArgumentException("Invalid search query.");
            using(var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct))
            using(var request = new HttpRequestMessage(HttpMethod.Post,"https://html.duckduckgo.com/html/"))
            {
                deadline.CancelAfter(TimeSpan.FromSeconds(15)); request.Headers.UserAgent.ParseAdd("CampusChat/0.2");
                request.Content = new FormUrlEncodedContent(new[] { new KeyValuePair<string,string>("q",query) });
                using(var response = await transport.SendAsync(request,deadline.Token).ConfigureAwait(false))
                {
                    if(!response.IsSuccessStatusCode) throw new ChatServiceException("search_unavailable","网络搜索暂时不可用。",(int)response.StatusCode);
                    using(deadline.Token.Register(() => response.Dispose()))
                    {
                        var html = await ChatCancellation.WaitAsync(response.Content.ReadAsStringAsync(),deadline.Token).ConfigureAwait(false);
                        if(html.Length > 2 * 1024 * 1024) throw new ChatServiceException("search_too_large","搜索结果超出限制。");
                        var results = new JArray();
                        foreach(Match match in Regex.Matches(html,@"<a\b(?=[^>]*class=[""'][^""']*result__a[^""']*[""'])(?=[^>]*href=[""'](?<url>[^""']+)[""'])[^>]*>(?<title>.*?)</a>",RegexOptions.Singleline | RegexOptions.IgnoreCase))
                        {
                            var url = WebUtility.HtmlDecode(match.Groups["url"].Value);
                            var redirect = Regex.Match(url,@"[?&]uddg=([^&]+)"); if(redirect.Success) url = Uri.UnescapeDataString(redirect.Groups[1].Value);
                            if(!Uri.TryCreate(url,UriKind.Absolute,out var target) || target.Scheme != "https" && target.Scheme != "http") continue;
                            var title = WebUtility.HtmlDecode(Regex.Replace(match.Groups["title"].Value,"<[^>]+>",""));
                            results.Add(new JObject { ["title"] = title, ["url"] = target.AbsoluteUri }); if(results.Count == 5) break;
                        }
                        return new JObject { ["source"] = "DuckDuckGo", ["query"] = query, ["results"] = results, ["status"] = results.Count > 0 ? "ok" : "no_results_or_challenge" };
                    }
                }
            }
        }
    }
}
