using System;
using System.Collections.Generic;
using System.Text;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace Campus.Story.Editor
{
    internal sealed class AdvLexer
    {
        readonly string text;
        readonly int line;
        int position;
        int ordinal;

        internal AdvLexer(string text, int line, int ordinal)
        {
            this.text = text;
            this.line = line;
            this.ordinal = ordinal;
        }

        internal int Position => position;
        internal int Ordinal => ordinal;
        bool End => position >= text.Length;
        char Current => End ? '\0' : text[position];

        internal bool HasCommand()
        {
            SkipSpaces();
            return !End;
        }

        internal AdvCommand ReadCommand()
        {
            int beginning = position;
            int commandOrdinal = ++ordinal;
            Expect('[');
            SkipSpaces();
            string name = ReadName("command");
            var arguments = new List<AdvArgument>();
            SkipSpaces();
            while (!End && Current != ']')
            {
                string key = ReadName("attribute");
                SkipSpaces();
                Expect('=');
                int afterEquals = position;
                SkipSpaces();
                int valueStart = position;
                AdvCommand nested = null;
                JToken value;
                if (position != afterEquals && IsAssignment(position))
                    value = new JValue("");
                else if (Current == '[' && IsNestedCommand())
                {
                    nested = ReadCommand();
                    value = null;
                }
                else value = ReadValue();
                arguments.Add(new AdvArgument(key, text.Substring(valueStart, position - valueStart), value, nested));
                SkipSpaces();
            }
            Expect(']');
            return new AdvCommand(name, line, commandOrdinal, text.Substring(beginning, position - beginning), arguments);
        }

        bool IsNestedCommand()
        {
            int start = AfterSpaces(position + 1);
            if (start >= text.Length || !IsNameStart(text[start])) return false;
            int end = start + 1;
            while (end < text.Length && IsNamePart(text[end])) end++;
            string name = text.Substring(start, end - start);
            int next = AfterSpaces(end);
            return name is not ("true" or "false" or "null") || next >= text.Length || text[next] is not (',' or ']');
        }

        JToken ReadValue()
        {
            if (Current is '"' or '\'') return new JValue(ReadQuoted());
            if (IsJson(position)) return ReadJson();
            int start = position;
            while (!End && Current != ']')
            {
                if (Current == '\\' && position + 1 < text.Length)
                {
                    position += 2;
                    continue;
                }
                if (char.IsWhiteSpace(Current))
                {
                    int next = AfterSpaces(position);
                    if (next == text.Length || text[next] == ']' || IsAssignment(next)) break;
                }
                if (Current == ':' && position + 1 < text.Length && text[position + 1] == ':' &&
                    IsJson(position + 2))
                {
                    string kind = text.Substring(start, position - start);
                    position += 2;
                    return new JObject { ["type"] = kind, ["value"] = ReadJson() };
                }
                position++;
            }
            return new JValue(Unescape(text.Substring(start, position - start)));
        }

        bool IsJson(int index)
        {
            if (index >= text.Length) return false;
            char first = text[index];
            if (first == '[') return true;
            if (first == '\\' && index + 1 < text.Length) return text[index + 1] is '{' or '[';
            if (first != '{') return false;
            int next = AfterSpaces(index + 1);
            return next < text.Length && text[next] is '"' or '}';
        }

        JToken ReadJson()
        {
            var json = new StringBuilder();
            var closes = new Stack<char>();
            bool inString = false;
            do
            {
                if (End) throw Error("Unterminated JSON value");
                char ch = text[position++];
                if (inString)
                {
                    json.Append(ch);
                    if (ch == '\\' && !End) json.Append(text[position++]);
                    else if (ch == '"') inString = false;
                    continue;
                }
                if (ch == '\\' && !End && Current is '{' or '}' or '[' or ']')
                    ch = text[position++];
                json.Append(ch);
                if (ch == '"') inString = true;
                else if (ch is '{' or '[') closes.Push(ch == '{' ? '}' : ']');
                else if (ch is '}' or ']')
                {
                    if (closes.Count == 0 || closes.Pop() != ch) throw Error("Mismatched JSON delimiters");
                }
            } while (closes.Count != 0);

            try
            {
                return JToken.Parse(json.ToString());
            }
            catch (JsonException error)
            {
                throw Error($"Invalid JSON value ({error.Message})");
            }
        }

        string ReadQuoted()
        {
            char quote = text[position++];
            int start = position;
            while (!End)
            {
                char ch = text[position++];
                if (ch == '\\' && !End) position++;
                else if (ch == quote) return Unescape(text.Substring(start, position - start - 1));
            }
            throw Error("Unterminated quoted value");
        }

        static string Unescape(string value)
        {
            if (value.IndexOf('\\') < 0) return value;
            var result = new StringBuilder(value.Length);
            for (int index = 0; index < value.Length; index++)
            {
                char ch = value[index];
                if (ch == '\\' && index + 1 < value.Length)
                {
                    char escaped = value[index + 1];
                    switch (escaped)
                    {
                        case 'n': ch = '\n'; break;
                        case 'r': ch = '\r'; break;
                        case 't': ch = '\t'; break;
                        case '\\': case '"': case '\'': case '=': case '[': case ']': case ' ':
                            ch = escaped;
                            break;
                        default:
                            result.Append(ch);
                            continue;
                    }
                    index++;
                }
                result.Append(ch);
            }
            return result.ToString();
        }

        bool IsAssignment(int index)
        {
            if (index >= text.Length || !IsNameStart(text[index])) return false;
            do { index++; } while (index < text.Length && IsNamePart(text[index]));
            index = AfterSpaces(index);
            return index < text.Length && text[index] == '=';
        }

        string ReadName(string kind)
        {
            if (!IsNameStart(Current)) throw Error($"Expected an ADV {kind} name");
            int start = position++;
            while (IsNamePart(Current)) position++;
            return text.Substring(start, position - start);
        }

        static bool IsNameStart(char ch) => ch is >= 'a' and <= 'z' or >= 'A' and <= 'Z' or '_';
        static bool IsNamePart(char ch) => IsNameStart(ch) || ch is >= '0' and <= '9' or '-' or '.';

        void SkipSpaces() => position = AfterSpaces(position);

        int AfterSpaces(int index)
        {
            while (index < text.Length && char.IsWhiteSpace(text[index])) index++;
            return index;
        }

        void Expect(char expected)
        {
            if (Current != expected) throw Error($"Expected '{expected}'");
            position++;
        }

        FormatException Error(string message) => new($"{message} at column {position + 1}.");
    }
}
