using System;
using System.IO;
using UnityEditor;
using UnityEditor.AssetImporters;
using UnityEngine;

namespace Campus.Showcase.Editor
{
    [ScriptedImporter(2, new[] { "classroomtexture", "classroomsky" })]
    public sealed class ClassroomTextureImporter : ScriptedImporter
    {
        const int HeaderSize = 6 * sizeof(int);

        public override void OnImportAsset(AssetImportContext context)
        {
            byte[] bytes = File.ReadAllBytes(context.assetPath);
            int width = BitConverter.ToInt32(bytes, 0);
            var format = (TextureFormat)BitConverter.ToInt32(bytes, 8);
            int mipCount = BitConverter.ToInt32(bytes, 12);
            if (Path.GetExtension(context.assetPath) == ".classroomsky")
            {
                int height = BitConverter.ToInt32(bytes, 4);
                bool linear = BitConverter.ToInt32(bytes, 20) == 0;
                var sky = new Texture2D(width, height, format, mipCount, linear)
                {
                    name = Path.GetFileNameWithoutExtension(context.assetPath),
                    wrapModeU = TextureWrapMode.Repeat,
                    wrapModeV = TextureWrapMode.Clamp,
                    filterMode = FilterMode.Bilinear
                };
                var pixels = new byte[bytes.Length - HeaderSize];
                Buffer.BlockCopy(bytes, HeaderSize, pixels, 0, pixels.Length);
                sky.LoadRawTextureData(pixels);
                sky.Apply(false, true);
                context.AddObjectToAsset("Panorama", sky);
                context.SetMainObject(sky);
                return;
            }

            bool etc2 = format == TextureFormat.ETC2_RGBA8;
            var cube = new Cubemap(width, format, mipCount)
            {
                name = Path.GetFileNameWithoutExtension(context.assetPath),
                filterMode = FilterMode.Trilinear
            };
            int offset = HeaderSize;
            for (int face = 0; face < 6; face++)
            {
                for (int mip = 0, size = width; mip < mipCount; mip++, size = Mathf.Max(size / 2, 1))
                {
                    cube.SetPixelData(bytes, mip, (CubemapFace)face, offset);
                    int blocks = (size + 3) / 4;
                    offset += etc2 ? blocks * blocks * 16 : size * size * 4;
                }
            }
            if (offset != bytes.Length)
                throw new InvalidDataException($"Unexpected classroom cubemap size for {context.assetPath}.");
            cube.Apply(false, true);
            var data = new SerializedObject(cube);
            data.FindProperty("m_LightmapFormat").intValue = BitConverter.ToInt32(bytes, 16);
            data.FindProperty("m_ColorSpace").intValue = BitConverter.ToInt32(bytes, 20);
            data.ApplyModifiedPropertiesWithoutUndo();
            context.AddObjectToAsset("Cubemap", cube);
            context.SetMainObject(cube);
        }
    }
}
