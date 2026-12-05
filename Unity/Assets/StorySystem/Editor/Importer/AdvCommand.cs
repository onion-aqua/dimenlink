using System.Collections.Generic;
using System.Linq;
using Newtonsoft.Json.Linq;

namespace Campus.Story.Editor
{
    public sealed class AdvCommand
    {
        internal AdvCommand(string name, int line, int ordinal, string raw, IReadOnlyList<AdvArgument> arguments)
        {
            Name = name;
            Line = line;
            Ordinal = ordinal;
            Raw = raw;
            Arguments = arguments;
        }

        public string Name { get; }
        public int Line { get; }
        public int Ordinal { get; }
        public string Raw { get; }
        public IReadOnlyList<AdvArgument> Arguments { get; }
        public string BranchScope { get; internal set; } = "root";

        public AdvArgument Find(string key) => Arguments.FirstOrDefault(argument => argument.Key == key);
        public string Text(string key) => Find(key)?.Value is JValue value && value.Type == JTokenType.String
            ? (string)value : null;
        public IEnumerable<AdvCommand> Children(string key) =>
            Arguments.Where(argument => argument.Key == key && argument.Command != null).Select(argument => argument.Command);
    }

    public sealed class AdvArgument
    {
        internal AdvArgument(string key, string raw, JToken value, AdvCommand command)
        {
            Key = key;
            Raw = raw;
            Value = value;
            Command = command;
        }

        public string Key { get; }
        public string Raw { get; }
        public JToken Value { get; }
        public AdvCommand Command { get; }
    }

    public sealed class AdvDocument
    {
        public AdvDocument(string sourceFile) => SourceFile = sourceFile;

        public string SourceFile { get; }
        public List<AdvCommand> Commands { get; } = new();
        public List<StoryDiagnostic> Diagnostics { get; } = new();
    }
}
