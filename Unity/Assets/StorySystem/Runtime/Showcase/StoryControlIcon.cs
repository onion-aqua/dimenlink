using UnityEngine;
using UnityEngine.UI;

namespace Campus.Story
{
    [RequireComponent(typeof(CanvasRenderer))]
    sealed class StoryControlIcon : UnityEngine.UI.MaskableGraphic
    {
        public enum Kind { Fullscreen, Restore, Skip, History, Play, Fast, Pause }
        public Kind Shape { get; set; }

        public StoryControlIcon() => useLegacyMeshGeneration = false;

        protected override void OnPopulateMesh(VertexHelper mesh)
        {
            mesh.Clear();
            switch (Shape)
            {
                case Kind.Fullscreen:
                case Kind.Restore:
                    for (int horizontal = -1; horizontal <= 1; horizontal += 2)
                    for (int vertical = -1; vertical <= 1; vertical += 2)
                    {
                        float corner = Shape == Kind.Fullscreen ? 8 : 3;
                        float tip = Shape == Kind.Fullscreen ? 3 : 8;
                        Stroke(mesh, corner * horizontal, tip * vertical, corner * horizontal, corner * vertical);
                        Stroke(mesh, corner * horizontal, corner * vertical, tip * horizontal, corner * vertical);
                    }
                    break;
                case Kind.Skip:
                    Chevron(mesh, -6, 3);
                    Stroke(mesh, 7, -6, 7, 6);
                    break;
                case Kind.History:
                    Stroke(mesh, -3, 6, 8, 6);
                    Stroke(mesh, -3, 0, 8, 0);
                    Stroke(mesh, -3, -6, 8, -6);
                    Stroke(mesh, -8, 6, -7, 6);
                    Stroke(mesh, -8, 0, -7, 0);
                    Stroke(mesh, -8, -6, -7, -6);
                    break;
                case Kind.Pause:
                    Stroke(mesh, -4, -6, -4, 6);
                    Stroke(mesh, 4, -6, 4, 6);
                    break;
                case Kind.Play:
                    Chevron(mesh, -4, 6);
                    break;
                case Kind.Fast:
                    Chevron(mesh, -8, -1);
                    Chevron(mesh, 1, 8);
                    break;
            }
        }

        void Chevron(VertexHelper mesh, float start, float end)
        {
            Stroke(mesh, start, -5.5f, start, 5.5f);
            Stroke(mesh, start, 5.5f, end, 0);
            Stroke(mesh, end, 0, start, -5.5f);
        }

        void Stroke(VertexHelper mesh, float x1, float y1, float x2, float y2)
        {
            var from = new Vector2(x1, y1);
            var to = new Vector2(x2, y2);
            var direction = (to - from).normalized;
            var normal = new Vector2(-direction.y, direction.x) * .85f;
            int start = mesh.currentVertCount;
            mesh.AddVert(from + normal, color, Vector2.zero);
            mesh.AddVert(to + normal, color, Vector2.zero);
            mesh.AddVert(to - normal, color, Vector2.zero);
            mesh.AddVert(from - normal, color, Vector2.zero);
            mesh.AddTriangle(start, start + 1, start + 2);
            mesh.AddTriangle(start, start + 2, start + 3);
        }
    }
}
