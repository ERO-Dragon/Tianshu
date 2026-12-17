# minecraft:entity.inventory

读取身体带着的东西和身上穿着的东西：快捷栏、背包、装备位各一份，外加它正拿着容器里的第几格。

## 调用示例

```json
{"id":"minecraft:entity.inventory","args":{"body":"worker-1"}}
```

## 返回示例

```json
{"ok":true,"result":{"activeSlot":2,"hotbar":[{"at":{"index":2},"itemId":"minecraft:iron_axe","count":1}],"backpack":[{"at":{"index":9},"itemId":"minecraft:bread","count":6}],"equipment":[{"at":{"equip":"chest"},"itemId":"minecraft:iron_chestplate","count":1}]}}
```

`hotbar` 和 `backpack` 用槽位号寻址（`at.index`）；`equipment` 用位置名寻址（`at.equip`：head、chest、legs、feet、offhand）。

空槽不出现，所以“没有胸甲”就是 `equipment` 里没有 `chest`——不要当成一件数量为 0 的胸甲。

主手是 `activeSlot` 这个指针（`-1` 表示空手），指向容器里的某一格——可能在快捷栏，也可能在背包，不是第四个位置。拿 `entity.item.inspect` 查耐久和附魔时，用同一套寻址：包裹里的给 `slot`，身上穿的给 `equip`（主手就是它的槽位号，没有第二个名字）。
