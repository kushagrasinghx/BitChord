package com.music.bitchord.playback.dlna;

import java.io.StringReader;
import java.util.*;
import org.w3c.dom.*;
import org.xml.sax.InputSource;
import javax.xml.parsers.DocumentBuilderFactory;

// Only match UUIDs to discovered endpoints. Never follow URLs supplied in topology XML.
final class SonosRooms {
    final String leader;
    final Set<String> members = new LinkedHashSet<>();
    final Set<String> names = new LinkedHashSet<>();
    SonosRooms(String id) { leader=id; }
    static List<SonosRooms> parse(String xml) throws Exception {
        if (xml.length()>2000000 || xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY"))
            throw new IllegalArgumentException("Invalid topology");
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();
        f.setExpandEntityReferences(false);
        Document doc=f.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        List<SonosRooms> result=new ArrayList<>();
        NodeList groups=doc.getElementsByTagName("ZoneGroup");
        for(int i=0;i<groups.getLength();i++){
            Element group=(Element)groups.item(i);
            SonosRooms room=new SonosRooms(group.getAttribute("Coordinator"));
            if(room.leader.isEmpty()) continue;
            NodeList nodes=group.getElementsByTagName("*");
            boolean visible=false;
            for(int j=0;j<nodes.getLength();j++){
                Element e=(Element)nodes.item(j);
                String id=e.getAttribute("UUID");
                if(id.isEmpty()) continue;
                if("Satellite".equals(e.getTagName())) { room.members.add(id); continue; }
                if(!"ZoneGroupMember".equals(e.getTagName())) continue;
                room.members.add(id);
                if("1".equals(e.getAttribute("Invisible"))) continue;
                if(room.leader.equals(id)) visible=true;
                String name=e.getAttribute("ZoneName").trim();
                if(!name.isEmpty()) room.names.add(name);
            }
            if(visible) result.add(room);
        }
        return result;
    }
}
