# minecraft:inventory.inspect

读取自己带着的东西和身上穿着的东西：快捷栏、背包、装备位各一份，外加当前选中快捷栏的第几格。

## 调用示例

```json
{"id":"minecraft:inventory.inspect","args":{}}
```

## 返回示例

```json
{"ok":true,"result":{"activeSlot":2,"hotbar":[{"at":{"index":2},"itemId":"minecraft:iron_axe","count":1}],"backpack":[{"at":{"index":9},"itemId":"minecraft:bread","count":6}],"equipment":[{"at":{"equip":"head"},"itemId":"minecraft:iron_helmet","count":1}]}}
```

`hotbar` 和 `backpack` 用槽位号寻址（`at.index`）；`equipment` 用位置名寻址（`at.equip`：head、chest、legs、feet、offhand）。

空槽不出现，所以“没戴头盔”就是 `equipment` 里没有 `head`——不要当成一件数量为 0 的头盔。

主手是 `activeSlot` 这个指针（`-1` 表示空手），指向容器里的某一格——通常在快捷栏，也可能在背包。查耐久和附魔用 `item.inspect`，寻址和这里一致：包裹里的给 `slot`，身上穿的给 `equip`（主手就是它的槽位号）。
