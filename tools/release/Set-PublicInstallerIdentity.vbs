Option Explicit

Dim installer, database, query, row, component, packageSummary
Dim componentIds, id, publicId
Set installer = CreateObject("WindowsInstaller.Installer")
Set database = installer.OpenDatabase(WScript.Arguments.Item(0), 1)

Set query = database.OpenView("SELECT `Component_` FROM `Shortcut` WHERE `Directory_`='DesktopFolder'")
query.Execute
Set row = query.Fetch
If row Is Nothing Then WScript.Quit 2
component = row.StringData(1)
Set row = query.Fetch
If Not row Is Nothing Then WScript.Quit 2
query.Close

Set query = database.OpenView("UPDATE `Shortcut` SET `Name`='CSDPUB~1|CloudStream Desktop (Public)' WHERE `Directory_`='DesktopFolder'")
query.Execute
query.Close

Set query = database.OpenView("UPDATE `Registry` SET `Key`='Software\snk-016\CloudStream Desktop\Installer', `Name`='PublicDesktopShortcut' WHERE `Component_`='" & component & "'")
query.Execute
query.Close

' jpackage derives file and shortcut component GUIDs from relative paths.
' Apply the public mask to every GUID, preserving its UUID version and variant.
' The same input GUID will map to the same output in a future public version.
Set componentIds = CreateObject("Scripting.Dictionary")
Set query = database.OpenView("SELECT `Component`, `ComponentId` FROM `Component`")
query.Execute
Do
    Set row = query.Fetch
    If row Is Nothing Then Exit Do
    id = row.StringData(2)
    If Len(id) > 0 Then componentIds.Add row.StringData(1), PublicComponentId(id)
Loop
query.Close
For Each component In componentIds.Keys
    publicId = componentIds(component)
    Set query = database.OpenView("UPDATE `Component` SET `ComponentId`='" & publicId & "' WHERE `Component`='" & component & "'")
    query.Execute
    query.Close
Next

Set packageSummary = database.SummaryInformation(1)
packageSummary.Property(9) = WScript.Arguments.Item(1)
packageSummary.Persist
database.Commit

Function PublicComponentId(id)
    Const mask = "{85CF160C-B26F-0076-3222-EEF58F253C63}"
    Dim position, digit, output
    If Len(id) <> Len(mask) Then WScript.Quit 3
    output = ""
    For position = 1 To Len(id)
        digit = Mid(id, position, 1)
        If InStr(1, "0123456789ABCDEF", UCase(digit), vbBinaryCompare) > 0 Then
            output = output & Hex(CInt("&H" & digit) Xor CInt("&H" & Mid(mask, position, 1)))
        Else
            output = output & digit
        End If
    Next
    PublicComponentId = output
End Function
