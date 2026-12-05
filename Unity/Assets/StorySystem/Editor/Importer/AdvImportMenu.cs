#if UNITY_EDITOR
using System.IO;
using System.Linq;
using UnityEditor;
using UnityEngine;

namespace Campus.Story.Editor
{
    public static class AdvImportMenu
    {
        [MenuItem("Window/CampusShowcase/Import Audited ADV")]
        public static void ImportAuditedSources()
        {
            string root = Path.GetDirectoryName(Application.dataPath);
            string imported = Path.Combine(root, "Assets/StorySystem/Imported");
            var report = AdvBatchImporter.ImportAuditedSources(root, imported);
            string golden = Path.Combine(imported, "adv_dear_fktn_001.json");
            string scripts = Path.Combine(Application.dataPath, "Resources/StorySystem/Scripts");
            try
            {
                var script = StoryJson.Read<StoryScript>(File.ReadAllText(golden));
                var diagnostics = StoryScriptValidator.Validate(script);
                if (script?.ScriptId != "adv_dear_fktn_001" || diagnostics.Any(StoryScriptValidator.IsBlocking))
                    throw new InvalidDataException("The imported Golden Sample has an invalid script ID or graph.");
                Directory.CreateDirectory(scripts);
                File.Copy(golden, Path.Combine(scripts, Path.GetFileName(golden)), overwrite: true);
            }
            catch (System.Exception error) when (error is IOException or System.UnauthorizedAccessException or Newtonsoft.Json.JsonException)
            {
                Debug.LogError("ADV Golden Sample export failed. " + error.Message);
            }
            AssetDatabase.Refresh();
            Debug.Log($"ADV import files={report.Files} successful={report.SuccessfulFiles} recovered={report.RecoveredFiles} failed={report.FailedFiles}");
        }
    }
}
#endif
