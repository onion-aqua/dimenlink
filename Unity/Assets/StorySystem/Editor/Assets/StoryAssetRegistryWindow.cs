using System;
using System.Collections.Generic;
using System.Linq;
using UnityEditor;
using UnityEditor.UIElements;
using UnityEngine;
using UnityEngine.UIElements;

namespace Campus.Story.Editor
{
    public sealed partial class StoryAssetRegistryWindow : EditorWindow
    {
        const string All = "全部";
        const string Menu = "Window/CampusShowcase/Story Asset Registry";

        [MenuItem(Menu)]
        public static void Open() => GetWindow<StoryAssetRegistryWindow>("Story Asset Registry");

        public void CreateGUI()
        {
            ReleaseReviewPreview();
            var root = rootVisualElement;
            root.Clear();
            var toolbar = new Toolbar();
            root.Add(toolbar);
            var registry = StoryAssetRegistry.LoadDefault();
            toolbar.Add(new ToolbarButton(() =>
            {
                StoryAssetRegistryBuilder.BuildDefault();
                CreateGUI();
            }) { text = "生成注册表" });
            if (registry == null)
            {
                root.Add(new HelpBox("请先生成剧情资源注册表。", HelpBoxMessageType.Info));
                return;
            }

            var typeFilter = new ToolbarMenu { text = "类型" };
            var roleFilter = new ToolbarMenu { text = "角色" };
            var statusFilter = new ToolbarMenu { text = "状态" };
            toolbar.Add(typeFilter);
            toolbar.Add(roleFilter);
            toolbar.Add(statusFilter);
            var search = new ToolbarSearchField();
            search.style.flexGrow = 1;
            toolbar.Add(search);

            var matched = new List<StoryAsset>();
            var count = new Label();
            root.Add(count);
            var list = new ListView
            {
                fixedItemHeight = 20,
                itemsSource = matched,
                makeItem = () => new Label(),
                bindItem = (element, index) =>
                {
                    var entry = matched[index];
                    element.tooltip = entry.AssetId;
                    ((Label)element).text = string.Join("  ·  ", entry.Type, entry.SourceId,
                        entry.CharacterId ?? "通用", entry.StatusId);
                }
            };
            var panes = new TwoPaneSplitView(0, 300, TwoPaneSplitViewOrientation.Horizontal);
            panes.style.flexGrow = 1;
            root.Add(panes);
            panes.Add(list);
            var details = new ScrollView();
            details.contentContainer.style.paddingLeft = 10;
            details.contentContainer.style.paddingRight = 10;
            panes.Add(details);
            var detail = new Label();
            detail.selection.isSelectable = true;
            var locate = new Button { text = "定位项目资源" };
            details.Add(detail);
            details.Add(locate);
            var review = new VisualElement();
            details.Add(review);
            locate.SetEnabled(false);
            var catalog = ReadReviewCatalog();
            StoryAsset selected = null;
            locate.clicked += () =>
            {
                if (string.IsNullOrEmpty(selected?.RuntimePath)) return;
                var asset = AssetDatabase.LoadMainAssetAtPath(selected.RuntimePath);
                Selection.activeObject = asset;
                EditorGUIUtility.PingObject(asset);
            };
            list.selectionChanged += rows =>
            {
                selected = rows.OfType<StoryAsset>().FirstOrDefault();
                detail.text = selected == null ? "" :
                    $"{selected.AssetId} · {selected.StatusId}\n" +
                    $"{selected.RuntimePath ?? selected.RuntimeKey ?? "待映射"}\n" +
                    $"{selected.SourceBundle ?? ""} {selected.SourcePathId ?? selected.SourceClipName ?? ""}\n" +
                    $"{selected.VerifiedBy ?? ""}";
                detail.style.height = selected == null ? 0 : 64;
                locate.SetEnabled(!string.IsNullOrEmpty(selected?.RuntimePath));
                DrawReview(review, registry, selected, catalog, () =>
                {
                    int index = list.selectedIndex + 1;
                    if (index >= matched.Count) return;
                    list.selectedIndex = index;
                    list.ScrollToItem(index);
                });
            };

            string type = All, role = All, status = All;
            AddChoices(typeFilter, registry.Entries.Select(entry => entry.Type), value => type = value);
            AddChoices(roleFilter, registry.Entries.Select(entry => entry.CharacterId), value => role = value);
            AddChoices(statusFilter, registry.Entries.Select(entry => entry.StatusId), value => status = value);
            search.RegisterValueChangedCallback(_ => Refresh());
            Refresh();

            void AddChoices(ToolbarMenu menu, IEnumerable<string> values, Action<string> setter)
            {
                string label = menu.text;
                foreach (string choice in values.Where(value => !string.IsNullOrEmpty(value))
                    .Distinct().OrderBy(value => value, StringComparer.Ordinal).Prepend(All))
                    menu.menu.AppendAction(choice, _ =>
                    {
                        setter(choice);
                        menu.text = label + " · " + choice;
                        Refresh();
                    });
            }

            void Refresh()
            {
                string query = search.value.Trim();
                list.ClearSelection();
                matched.Clear();
                matched.AddRange(registry.Entries.Where(entry =>
                    (type == All || entry.Type == type) && (role == All || entry.CharacterId == role) &&
                    (status == All || entry.StatusId == status) &&
                    (query.Length == 0 || Contains(entry.SourceId) || Contains(entry.AssetId) || Contains(entry.RuntimePath))));
                count.text = $"{matched.Count} / {registry.Entries.Count}";
                list.Rebuild();

                bool Contains(string value) => value?.IndexOf(query, StringComparison.OrdinalIgnoreCase) >= 0;
            }
        }
    }
}
