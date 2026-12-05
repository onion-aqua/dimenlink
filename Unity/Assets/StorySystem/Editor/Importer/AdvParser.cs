using System;
using System.IO;
using Newtonsoft.Json.Linq;

namespace Campus.Story.Editor
{
    public static class AdvParser
    {
        public static AdvDocument Parse(string sourceFile, string text)
        {
            var document = new AdvDocument(sourceFile);
            using var reader = new StringReader(text);
            int lineNumber = 0;
            int ordinal = 0;
            string line;
            while ((line = reader.ReadLine()) != null)
            {
                lineNumber++;
                var lexer = new AdvLexer(line, lineNumber, ordinal);
                while (lexer.HasCommand())
                {
                    int start = lexer.Position;
                    int commandOrdinal = lexer.Ordinal + 1;
                    try
                    {
                        document.Commands.Add(lexer.ReadCommand());
                    }
                    catch (FormatException error)
                    {
                        string raw = line.Substring(start);
                        var malformed = new AdvCommand("invalid", lineNumber, commandOrdinal, raw, Array.Empty<AdvArgument>());
                        document.Commands.Add(malformed);
                        document.Diagnostics.Add(new StoryDiagnostic
                        {
                            Code = "invalid_command",
                            Severity = "error",
                            Stage = "parse",
                            Message = error.Message,
                            Source = Reference(sourceFile, malformed)
                        });
                        break;
                    }
                }
                ordinal = lexer.Ordinal;
            }
            return document;
        }

        internal static StorySourceReference Reference(string file, AdvCommand command, string rawTime = null) => new()
        {
            File = file, Line = command.Line, CommandOrdinal = command.Ordinal,
            BranchScope = command.BranchScope, RawCommand = command.Raw, RawTime = rawTime
        };

        internal static JArray ArgumentsJson(AdvCommand command)
        {
            var arguments = new JArray();
            foreach (var argument in command.Arguments)
            {
                var value = argument.Command == null
                    ? argument.Value?.DeepClone()
                    : new JObject { ["name"] = argument.Command.Name, ["arguments"] = ArgumentsJson(argument.Command) };
                arguments.Add(new JObject { ["key"] = argument.Key, ["value"] = value });
            }
            return arguments;
        }
    }
}
