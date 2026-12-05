using System;
using System.Collections.Generic;
using System.IO;
using System.IO.Compression;
using System.Linq;
using Newtonsoft.Json.Linq;
using UnityEngine;

namespace Campus.Showcase
{
    /// <summary>Lossless source records; unknown parameters stay in the record instead of being replaced by defaults.</summary>
    public sealed class OriginalPhysicsConfiguration
    {
        public sealed class Component
        {
            public string part,type,name,parentName;public bool enabled,inScope;
            public Vector3 localPosition,localScale;public Quaternion localRotation;
            public JObject record,data;
            public string Reference(string field)=>((JArray)record["resolved_references"]).Cast<JObject>().Where(r=>(string)r["field"]==field).Select(r=>(string)r["bone_name"]).FirstOrDefault();
        }
        public string outfitId,characterId;
        public Component[] components;
        public static OriginalPhysicsConfiguration Parse(ShowcaseOriginalPhysicsProfile profile)
        {
            var json=JObject.Parse(profile.originalConfiguration.text);
            if((string)json["outfitId"]!=profile.outfitId)throw new InvalidOperationException("Original physics outfit mismatch");
            var result=new OriginalPhysicsConfiguration{outfitId=profile.outfitId,characterId=profile.characterId};
            var records=new List<Component>();
            foreach (var part in (JArray)json["parts"]) records.AddRange(ParseComponents(part));
            var ordered=new List<Component>();
            foreach(var part in (JArray)json["componentRegistrationOrder"]){
                var lookup=records.Where(c=>c.part==(string)part["part"]).ToDictionary(c=>c.record["component_path_id"].ToString());
                foreach(var id in (JArray)part["componentPathIds"]){
                    if(!lookup.TryGetValue(id.ToString(),out var component))throw new InvalidOperationException("Unknown or duplicate original registration component: "+id);
                    ordered.Add(component);lookup.Remove(id.ToString());
                }
                if(lookup.Count!=0)throw new InvalidOperationException("Incomplete original component registration order");
            }
            if(ordered.Count!=records.Count)throw new InvalidOperationException("Original component registration count differs");
            result.components=ordered.ToArray();return result;
        }

        internal static Component[] LoadWardrobePart(string character, string id) => ReadWardrobePart(character, id, true);

        internal static bool HasWardrobePart(string character, string id) => ReadWardrobePart(character, id, false) != null;

        static Component[] ReadWardrobePart(string character, string id, bool loadComponents)
        {
            var archiveAsset = Resources.Load<TextAsset>("Showcase/Wardrobe/PartPhysics/" + character);
            if (archiveAsset == null) return null;
            try
            {
                using var stream = new MemoryStream(archiveAsset.bytes);
                using var archive = new ZipArchive(stream, ZipArchiveMode.Read);
                var entry = archive.GetEntry(id + ".json");
                if (entry == null) return null;
                if (!loadComponents) return Array.Empty<Component>();
                using var reader = new StreamReader(entry.Open());
                return ParseComponents(JObject.Parse(reader.ReadToEnd())).ToArray();
            }
            finally { Resources.UnloadAsset(archiveAsset); }
        }

        static IEnumerable<Component> ParseComponents(JToken part)
        {
            foreach (JObject source in (JArray)part["components"])
            {
                var bone = source["bone"];
                string name = (string)bone["name"];
                yield return new Component {
                    part = (string)part["part"], type = (string)source["class"], name = name,
                    parentName = (string)bone["parent_name"], enabled = (bool)source["enabled"],
                    inScope = !new[]{"Skin", "Bust", "Breast"}.Any(t => name.IndexOf(t, StringComparison.OrdinalIgnoreCase) >= 0),
                    localPosition = Vector(bone["local_position"]), localRotation = Rotation(bone["local_rotation"]),
                    localScale = Vector(bone["local_scale"]), record = source, data = (JObject)source["data"]
                };
            }
        }
        public static float Number(JToken token)
        {
            if(token==null)throw new InvalidOperationException("Missing original physics field");
            float value=(float)token;if(float.IsNaN(value)||float.IsInfinity(value))throw new InvalidOperationException("Non-finite source physics field");return value;
        }
        public static Vector3 Vector(JToken token)=>new Vector3(Number(token["x"]),Number(token["y"]),Number(token["z"]));
        public static Quaternion Rotation(JToken token){if(token["value"]!=null)token=token["value"];return new Quaternion(Number(token["x"]),Number(token["y"]),Number(token["z"]),Number(token["w"]));}
        public static bool Flag(JToken token)=>token.Type==JTokenType.Boolean?(bool)token:(int)token!=0;
    }
}
