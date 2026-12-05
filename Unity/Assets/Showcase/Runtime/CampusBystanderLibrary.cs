using System;
using UnityEngine;

namespace Campus.Showcase
{
    public sealed class CampusBystanderLibrary : ScriptableObject
    {
        [Serializable]
        public sealed class Model
        {
            public GameObject prefab;
            public AnimationClip idle, walk;
        }

        public Model[] models;
    }
}
