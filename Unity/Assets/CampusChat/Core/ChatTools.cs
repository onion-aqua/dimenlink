using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using Newtonsoft.Json.Linq;

namespace Campus.Chat
{
    public sealed class ChatToolContext
    {
        public ConversationState Conversation;
        public RoleplayProfile Character;
        public string TurnId;
    }
    public interface IChatTool
    {
        ToolDefinition Definition { get; }
        Task<JToken> ExecuteAsync(JObject arguments, ChatToolContext context, CancellationToken cancellationToken);
    }
    public interface IToolConfirmation
    {
        Task<bool> ConfirmAsync(ToolDefinition tool, JObject arguments, CancellationToken cancellationToken);
    }
    public sealed class DelegateChatTool : IChatTool
    {
        public ToolDefinition Definition { get; }
        readonly Func<JObject, ChatToolContext, CancellationToken, Task<JToken>> execute;
        public DelegateChatTool(ToolDefinition definition, Func<JObject, ChatToolContext, CancellationToken, Task<JToken>> handler)
        { Definition = definition ?? throw new ArgumentNullException(nameof(definition)); execute = handler ?? throw new ArgumentNullException(nameof(handler)); }
        public Task<JToken> ExecuteAsync(JObject a, ChatToolContext c, CancellationToken t) => execute(a, c, t);
    }
    public sealed class ChatToolRegistry
    {
        readonly Dictionary<string, IChatTool> tools = new Dictionary<string, IChatTool>(StringComparer.Ordinal);
        readonly object sync = new object();
        public IToolConfirmation Confirmation { get; set; }
        public void Register(IChatTool tool)
        {
            if (tool == null || !System.Text.RegularExpressions.Regex.IsMatch(tool.Definition.Name ?? "", @"^[a-zA-Z_][a-zA-Z0-9_-]{0,63}$")) throw new ArgumentException("Invalid tool name.");
            lock (sync) tools[tool.Definition.Name] = tool;
        }
        public void Remove(string name) { lock (sync) tools.Remove(name); }
        public List<ToolDefinition> Definitions { get { lock (sync) return tools.Values.Select(t => ChatJson.Clone(t.Definition)).ToList(); } }
        public async Task<string> ExecuteAsync(ToolCall call, ChatToolContext context, CancellationToken ct)
        {
            ct.ThrowIfCancellationRequested();
            IChatTool tool; lock (sync) tools.TryGetValue(call.Name ?? "", out tool);
            if (tool == null) return Error("unavailable", "工具未注册，未执行任何操作。");
            JObject args;
            try
            {
                if ((call.Arguments?.Length ?? 0) > 65536) throw new FormatException();
                args = ChatJson.Deserialize<JObject>(call.Arguments ?? "{}");
                if (args == null) throw new FormatException();
                Validate(args, tool.Definition.Parameters);
            }
            catch (Exception e) when (e is Newtonsoft.Json.JsonException || e is FormatException) { return Error("invalid_arguments", "工具参数不符合定义。"); }
            if (tool.Definition.RequiresUserConfirmation && (Confirmation == null || !await Confirmation.ConfirmAsync(ChatJson.Clone(tool.Definition), (JObject)args.DeepClone(), ct).ConfigureAwait(false)))
                return Error("not_approved", "应用未获得本次操作的用户确认。");
            try
            {
                ct.ThrowIfCancellationRequested();
                var isolated = new ChatToolContext { Conversation = ChatJson.Clone(context.Conversation), Character = ChatJson.Clone(context.Character), TurnId = context.TurnId };
                var result = await tool.ExecuteAsync(args, isolated, ct).ConfigureAwait(false);
                ct.ThrowIfCancellationRequested();
                var text = (result ?? JValue.CreateNull()).ToString(Newtonsoft.Json.Formatting.None);
                if(text.Length > 32000) return Error("result_too_large", "工具结果超出限制。");
                if(tool.Definition.MutatesState && (bool?)(result as JObject)?["ok"] != false)
                    context.Conversation.State = (JObject)isolated.Conversation.State.DeepClone();
                return text;
            }
            catch (OperationCanceledException) { throw; }
            catch (Exception) { return Error("execution_failed", "工具执行失败；未确认完成，请勿宣称成功。"); }
        }
        static string Error(string code, string message) => new JObject { ["ok"] = false, ["code"] = code, ["message"] = message }.ToString(Newtonsoft.Json.Formatting.None);
        static void Validate(JObject args, JObject schema)
        {
            var remainingNodes = 4096;
            void Visit(JToken value, JObject rule, int depth)
            {
                if (--remainingNodes < 0 || depth > 32 || value == null) throw new FormatException("Tool arguments exceed structural limits.");
                rule = rule ?? new JObject();
                if (rule["$ref"] != null) throw new FormatException("Tool schemas must expand references before registration.");
                bool MatchesType(string type)
                {
                    switch (type)
                    {
                        case "null": return value.Type == JTokenType.Null;
                        case "string": return value.Type == JTokenType.String;
                        case "integer": return value.Type == JTokenType.Integer;
                        case "number": return value.Type == JTokenType.Integer || value.Type == JTokenType.Float;
                        case "boolean": return value.Type == JTokenType.Boolean;
                        case "object": return value.Type == JTokenType.Object;
                        case "array": return value.Type == JTokenType.Array;
                        default: return false;
                    }
                }
                if (rule["type"] is JValue singleType && singleType.Type == JTokenType.String && !MatchesType((string)singleType)) throw new FormatException("Incorrect argument type.");
                if (rule["type"] is JArray types && !types.Values<string>().Any(MatchesType)) throw new FormatException("Incorrect argument type.");
                if (rule["enum"] is JArray values && !values.Any(v => JToken.DeepEquals(v, value))) throw new FormatException("Argument is outside its enum.");
                if (rule["const"] != null && !JToken.DeepEquals(rule["const"], value)) throw new FormatException("Argument does not match its constant.");
                if (value is JObject obj)
                {
                    if (rule["required"] is JArray required)
                        foreach (var key in required.Values<string>()) if (obj.Property(key) == null) throw new FormatException("A required argument is missing.");
                    var count = obj.Count;
                    if (count < ((int?)rule["minProperties"] ?? 0) || count > ((int?)rule["maxProperties"] ?? 4096)) throw new FormatException("Incorrect property count.");
                    var properties = rule["properties"] as JObject;
                    foreach (var property in obj.Properties())
                    {
                        var propertyRule = properties?[property.Name] as JObject;
                        if (propertyRule == null)
                        {
                            if (rule["additionalProperties"]?.Type == JTokenType.Boolean && !(bool)rule["additionalProperties"]) throw new FormatException("Unexpected argument property.");
                            propertyRule = rule["additionalProperties"] as JObject;
                        }
                        Visit(property.Value, propertyRule, depth + 1);
                    }
                }
                else if (value is JArray array)
                {
                    if (array.Count < ((int?)rule["minItems"] ?? 0) || array.Count > ((int?)rule["maxItems"] ?? 4096)) throw new FormatException("Incorrect array length.");
                    var tuple = rule["prefixItems"] as JArray ?? rule["items"] as JArray;
                    for (var index = 0; index < array.Count; index++)
                    {
                        var itemRule = tuple != null && index < tuple.Count ? tuple[index] as JObject : rule["items"] as JObject;
                        if (tuple != null && index >= tuple.Count)
                        {
                            var additional = rule["prefixItems"] == null ? rule["additionalItems"] : rule["items"];
                            if (additional?.Type == JTokenType.Boolean && !(bool)additional) throw new FormatException("Unexpected array item.");
                            itemRule = additional as JObject;
                        }
                        Visit(array[index], itemRule, depth + 1);
                        if ((bool?)rule["uniqueItems"] == true)
                            for (var prior = 0; prior < index; prior++) if (JToken.DeepEquals(array[index], array[prior])) throw new FormatException("Duplicate array item.");
                    }
                }
                else if (value.Type == JTokenType.String)
                {
                    var text = (string)value;
                    var length = text.Length - text.Count(char.IsLowSurrogate);
                    if (length < ((int?)rule["minLength"] ?? 0) || length > ((int?)rule["maxLength"] ?? 8000)) throw new FormatException("Incorrect string length.");
                    if (rule["pattern"]?.Type == JTokenType.String)
                    {
                        try
                        {
                            if (!System.Text.RegularExpressions.Regex.IsMatch(text, (string)rule["pattern"], System.Text.RegularExpressions.RegexOptions.CultureInvariant, TimeSpan.FromMilliseconds(100)))
                                throw new FormatException("Argument does not match its pattern.");
                        }
                        catch (ArgumentException error) { throw new FormatException("Invalid tool pattern.", error); }
                        catch (System.Text.RegularExpressions.RegexMatchTimeoutException error) { throw new FormatException("Tool pattern exceeded its evaluation limit.", error); }
                    }
                }
                else if (value.Type == JTokenType.Integer || value.Type == JTokenType.Float)
                {
                    if (!double.TryParse(value.ToString(), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out var number) || double.IsNaN(number) || double.IsInfinity(number))
                        throw new FormatException("Invalid numeric argument.");
                    var minimum = (double?)rule["minimum"]; var maximum = (double?)rule["maximum"];
                    if (minimum.HasValue && number < minimum.Value || maximum.HasValue && number > maximum.Value) throw new FormatException("Number is outside bounds.");
                    var exclusiveMinimum = rule["exclusiveMinimum"]; var exclusiveMaximum = rule["exclusiveMaximum"];
                    if (exclusiveMinimum?.Type == JTokenType.Boolean)
                    { if ((bool)exclusiveMinimum && minimum.HasValue && number <= minimum.Value) throw new FormatException("Number must exceed minimum."); }
                    else if (exclusiveMinimum != null && number <= (double)exclusiveMinimum) throw new FormatException("Number must exceed minimum.");
                    if (exclusiveMaximum?.Type == JTokenType.Boolean)
                    { if ((bool)exclusiveMaximum && maximum.HasValue && number >= maximum.Value) throw new FormatException("Number must be below maximum."); }
                    else if (exclusiveMaximum != null && number >= (double)exclusiveMaximum) throw new FormatException("Number must be below maximum.");
                    if (rule["multipleOf"] != null)
                    {
                        var divisor = (double)rule["multipleOf"];
                        var ratio = number / divisor;
                        if (!(divisor > 0) || double.IsNaN(ratio) || double.IsInfinity(ratio) || Math.Abs(ratio - Math.Round(ratio)) > 1e-9 * Math.Max(1, Math.Abs(ratio)))
                            throw new FormatException("Number is not a valid multiple.");
                    }
                }
            }
            Visit(args, schema, 0);
        }
        public static ChatToolRegistry CreateDefault(HybridMemoryRetriever retriever)
        {
            var registry = new ChatToolRegistry();
            registry.Register(new DelegateChatTool(new ToolDefinition { Name = "get_local_datetime", Description = "获取本机当前时间与时区。" },
                (a,c,t) => Task.FromResult<JToken>(new JObject { ["datetime"] = DateTimeOffset.Now.ToString("O"), ["timezone"] = TimeZoneInfo.Local.Id })));
            registry.Register(new DelegateChatTool(new ToolDefinition { Name = "lookup_character", Description = "读取当前角色已配置的身份资料，不补充未录入事实。" },
                (a,c,t) => Task.FromResult<JToken>(new JObject { ["id"] = c.Character.CharacterId, ["name"] = c.Character.DisplayName, ["profile"] = c.Character.CharacterPrompt })));
            registry.Register(new DelegateChatTool(new ToolDefinition { Name = "search_memory", Description = "检索当前角色的历史与记忆，返回实际检索模式和证据。", Parameters = new JObject { ["type"] = "object", ["properties"] = new JObject { ["query"] = new JObject { ["type"] = "string", ["maxLength"] = 300 } }, ["required"] = new JArray("query"), ["additionalProperties"] = false } },
                async (a,c,t) => c.Character.MemoryEnabled && c.Character.RagEnabled ? JObject.Parse(ChatJson.Serialize(await retriever.SearchAsync(c.Conversation, (string)a["query"], t).ConfigureAwait(false))) : new JObject { ["mode"] = "disabled", ["hits"] = new JArray() }));
            return registry;
        }
    }

    // Register these adapters only after the host has real capability and permission.
    public interface IWebSearchService { Task<JToken> SearchAsync(string query, CancellationToken ct); }
    public interface IDeviceContextService
    {
        Task<JToken> GetLocationAsync(CancellationToken ct);
        Task<JToken> ListLaunchableAppsAsync(CancellationToken ct);
    }
    public static class OptionalChatTools
    {
        public static void RegisterWebSearch(ChatToolRegistry registry, IWebSearchService service)
        {
            if (service == null) throw new ArgumentNullException(nameof(service));
            registry.Register(new DelegateChatTool(new ToolDefinition { Name = "web_search", Description = "搜索网络，返回带来源链接的实际结果。", Parameters = new JObject { ["type"] = "object", ["properties"] = new JObject { ["query"] = new JObject { ["type"] = "string", ["maxLength"] = 300 } }, ["required"] = new JArray("query") } }, (a,c,t) => service.SearchAsync((string)a["query"], t)));
        }
        public static void RegisterDevice(ChatToolRegistry registry, IDeviceContextService service)
        {
            if (service == null) throw new ArgumentNullException(nameof(service));
            registry.Register(new DelegateChatTool(new ToolDefinition { Name = "get_current_location", Description = "经用户确认后读取设备位置。", RequiresUserConfirmation = true }, (a,c,t) => service.GetLocationAsync(t)));
            registry.Register(new DelegateChatTool(new ToolDefinition { Name = "list_launchable_apps", Description = "经用户确认后读取可启动应用列表。", RequiresUserConfirmation = true }, (a,c,t) => service.ListLaunchableAppsAsync(t)));
        }
    }
}
