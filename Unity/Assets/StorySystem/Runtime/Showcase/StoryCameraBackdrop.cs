using System;
using UnityEngine;
using UnityEngine.Rendering;

namespace Campus.Story
{
    sealed class StoryCameraBackdrop : IDisposable
    {
        readonly Camera camera;
        readonly GameObject quad;
        readonly Material material;
        Texture2D image;

        StoryCameraBackdrop(Camera camera, Shader shader)
        {
            this.camera = camera;
            quad = GameObject.CreatePrimitive(PrimitiveType.Quad);
            quad.name = "Story Background";
            UnityEngine.Object.Destroy(quad.GetComponent<MeshCollider>());
            quad.transform.SetParent(camera.transform, false);
            var renderer = quad.GetComponent<MeshRenderer>();
            renderer.shadowCastingMode = ShadowCastingMode.Off;
            renderer.receiveShadows = false;
            renderer.lightProbeUsage = LightProbeUsage.Off;
            material = new Material(shader);
            renderer.sharedMaterial = material;
        }

        public static StoryCameraBackdrop Create(Camera camera)
        {
            var shader = Resources.Load<Shader>("StorySystem/StoryBackdrop");
            return camera != null && shader != null ? new StoryCameraBackdrop(camera, shader) : null;
        }

        public bool IsVisible => quad != null && quad.activeSelf;

        public void Show(Texture2D texture)
        {
            image = texture;
            material.mainTexture = texture;
            quad.SetActive(true);
            FitCamera();
        }

        public void Hide()
        {
            if (IsVisible) quad.SetActive(false);
        }

        public void FitCamera()
        {
            if (!IsVisible || camera == null || image == null) return;
            float depth = Mathf.Lerp(camera.nearClipPlane, camera.farClipPlane, .95f);
            float height = 2 * depth * Mathf.Tan(camera.fieldOfView * Mathf.Deg2Rad / 2);
            float width = height * camera.aspect;
            float aspect = (float)image.width / image.height;
            quad.transform.position = camera.ViewportToWorldPoint(new Vector3(.5f, .5f, depth));
            quad.transform.localScale = new Vector3(Mathf.Max(width, height * aspect),
                Mathf.Max(height, width / aspect), 1);
        }

        public void Dispose()
        {
            if (quad != null) UnityEngine.Object.Destroy(quad);
            if (material != null) UnityEngine.Object.Destroy(material);
        }
    }
}
