using UnityEngine;

namespace Campus.Showcase
{
    internal static class DialogueCameraFraming
    {
        internal const float ScreenDrop = .20f;

        internal static void ConfigureProjection(Camera camera)
        {
            float fov = camera.fieldOfView;
            camera.usePhysicalProperties = true;
            camera.gateFit = Camera.GateFitMode.Vertical;
            camera.focalLength = Camera.FieldOfViewToFocalLength(fov, camera.sensorSize.y);
            camera.lensShift = new Vector2(0f, ScreenDrop);
        }

        // Fractions of the measured height from the floor to the character's head bone.
        internal static (float bottom, float halfWidth) Crop(string shot) => shot switch
        {
            "face_closeup" => (.90f, .085f),
            "chest_up" => (.735f, .135f),
            "knee_up" => (.29f, .16f),
            "full_body" => (-.025f, .17f),
            _ => (.54f, .15f)
        };

        internal static bool CallShot(string shot) => shot is "face_closeup" or "chest_up" or "waist_up";

        internal static bool SpeakerShot(string shot) => CallShot(shot) ||
            shot is "knee_up" or "full_body" or "speaker_upper_body";

        internal static float Yaw(string side) => side switch
        {
            "left_45" => -45f, "right_45" => 45f, _ => 0f
        };

        internal static float Elevation(string pitch, float natural) => pitch switch
        {
            "high" => 19f, "low" => -14f, _ => Mathf.Clamp(natural, -7f, 7f)
        };
    }
}
