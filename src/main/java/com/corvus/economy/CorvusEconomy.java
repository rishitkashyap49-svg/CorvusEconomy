package com.corvus.economy;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.NamespacedKey;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.lang.reflect.Method;
import java.util.*;

public final class CorvusEconomy extends JavaPlugin implements Listener, CommandExecutor {
    private Object economy;
    private Class<?> economyClass;
    private final Map<String, Category> categories = new LinkedHashMap<>();
    private final Map<Long, Listing> listings = new LinkedHashMap<>();
    private final Map<UUID, Double> pending = new HashMap<>();
    private File listingFile;
    private YamlConfiguration listingData;
    private File pendingFile;
    private YamlConfiguration pendingData;
    private long nextId = 1;
    private String prefix;

    @Override public void onEnable() {
        saveDefaultConfig();
        prefix = color(getConfig().getString("settings.prefix", "&8[&2&lCORVUS&8] "));
        if (!hookEconomy()) { getLogger().severe("Vault + an economy provider (e.g. EssentialsX Economy) are required."); getServer().getPluginManager().disablePlugin(this); return; }
        loadShop(); loadListings();
        Objects.requireNonNull(getCommand("shop")).setExecutor(this);
        Objects.requireNonNull(getCommand("ah")).setExecutor(this);
        Objects.requireNonNull(getCommand("corvuseconomy")).setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        for (Player p : Bukkit.getOnlinePlayers()) payPending(p);
        getLogger().info("CorvusEconomy enabled: " + categories.size() + " shop categories, " + listings.size() + " auction listings.");
    }

    private boolean hookEconomy() {
        try {
            economyClass = Class.forName("net.milkbowl.vault.economy.Economy");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration((Class) economyClass);
            if (rsp == null) return false;
            economy = rsp.getProvider();
            return economy != null;
        } catch (Throwable ex) { getLogger().warning("Could not hook Vault economy: " + ex.getMessage()); return false; }
    }
    private Object econ(String method, Class<?>[] types, Object... args) {
        try { Method m = economyClass.getMethod(method, types); return m.invoke(economy, args); }
        catch (Exception ex) { throw new IllegalStateException("Economy call failed: " + method, ex); }
    }
    private double balance(OfflinePlayer p) { return ((Number) econ("getBalance", new Class[]{OfflinePlayer.class}, p)).doubleValue(); }
    private boolean withdraw(OfflinePlayer p, double amount) { Object r=econ("withdrawPlayer",new Class[]{OfflinePlayer.class,double.class},p,amount); return responseSuccess(r); }
    private boolean deposit(OfflinePlayer p, double amount) { Object r=econ("depositPlayer",new Class[]{OfflinePlayer.class,double.class},p,amount); return responseSuccess(r); }
    private boolean responseSuccess(Object r) { try { return r != null && r.getClass().getField("transactionSuccess").getBoolean(r); } catch (Exception e) { getLogger().warning("Could not verify economy transaction: " + e.getMessage()); return false; } }
    private String format(double amount) { try { return (String)econ("format",new Class[]{double.class},amount); } catch (Exception e) { return String.format(Locale.US,"%.2f",amount); } }
    private static String color(String s) { return ChatColor.translateAlternateColorCodes('&', s == null ? "" : s); }
    private void msg(CommandSender s, String m) { s.sendMessage(prefix + color(m)); }

    private void loadShop() {
        categories.clear();
        File folder = new File(getDataFolder(), "shops");
        if (!folder.exists()) folder.mkdirs();
        String[] names = {"Blocks","Decoration","Dyes","Enchanting","Farming","Food","Miscellaneous","Mobs","Music","Ores","Potions","Redstone","SpawnEggs","Spawners","Workstations","Z_EverythingElse"};
        for (String name : names) {
            saveResourceIfMissing("shops/" + name + ".yml");
            saveResourceIfMissing("sections/" + name + ".yml");
            File f = new File(folder, name + ".yml");
            if (!f.isFile()) { getLogger().warning("Shop category file missing: " + f.getPath()); continue; }
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            File sf = new File(getDataFolder(), "sections/" + name + ".yml");
            YamlConfiguration sec = YamlConfiguration.loadConfiguration(sf);
            String title = sec.getString("item.displayname", sec.getString("item.name", name));
            Material icon = material(sec.getString("item.material"), Material.CHEST);
            List<ShopEntry> entries = new ArrayList<>();
            ConfigurationSection pages = y.getConfigurationSection("pages");
            if (pages == null) { getLogger().warning("No 'pages' section in shops/" + name + ".yml"); continue; }
            for (String page : pages.getKeys(false)) {
                ConfigurationSection pageSection = pages.getConfigurationSection(page);
                ConfigurationSection items = pageSection == null ? null : pageSection.getConfigurationSection("items");
                if (items == null) continue;
                for (String key : items.getKeys(false)) {
                    ConfigurationSection entry = items.getConfigurationSection(key);
                    if (entry == null) continue;
                    Material mat = material(entry.getString("material"), null);
                    if (mat == null || mat.isAir()) continue;
                    double buy = entry.getDouble("buy", -1), sell = entry.getDouble("sell", -1);
                    if ((!Double.isFinite(buy) || buy < 0) && (!Double.isFinite(sell) || sell < 0)) continue;
                    entries.add(new ShopEntry(mat, buy, sell, Math.max(1, entry.getInt("stack-size", 1))));
                }
            }
            if (!entries.isEmpty()) {
                categories.put(name, new Category(name, color(title), icon, entries));
                getLogger().info("Loaded shop category " + name + " (" + entries.size() + " items)");
            } else getLogger().warning("Shop category " + name + " contains no valid items; check material names and buy/sell prices.");
        }
        if (categories.isEmpty()) getLogger().severe("No shop categories loaded. Check plugins/CorvusEconomy/shops/*.yml; each category needs pages.<page>.items.<id>.material and a buy or sell price.");
    }
    private void saveResourceIfMissing(String path) { File f=new File(getDataFolder(),path); if(!f.exists()) { f.getParentFile().mkdirs(); saveResource(path,false); } }
    private Material material(String name, Material fallback) { if (name==null) return fallback; Material m=Material.matchMaterial(name); return m==null?fallback:m; }

    private void loadListings() {
        loadPending();
        listingFile = new File(getDataFolder(), "listings.yml"); listingData = YamlConfiguration.loadConfiguration(listingFile);
        ConfigurationSection root = listingData.getConfigurationSection("listings");
        if (root == null) return;
        for (String key : root.getKeys(false)) try {
            long id=Long.parseLong(key); String base="listings."+key;
            ItemStack item=listingData.getItemStack(base+".item"); UUID seller=UUID.fromString(listingData.getString(base+".seller"));
            double price=listingData.getDouble(base+".price"); String name=listingData.getString(base+".name","Unknown");
            if(item!=null&&!item.getType().isAir()&&seller!=null&&Double.isFinite(price)&&price>0){listings.put(id,new Listing(id,seller,name,item,price));nextId=Math.max(nextId,id+1);}
        } catch(Exception ex){getLogger().warning("Skipped invalid auction listing "+key);}
    }
    private void loadPending() {
        pendingFile = new File(getDataFolder(), "pending.yml");
        pendingData = YamlConfiguration.loadConfiguration(pendingFile);
        ConfigurationSection root = pendingData.getConfigurationSection("payments");
        if (root == null) return;
        for (String key : root.getKeys(false)) try {
            UUID id = UUID.fromString(key);
            double amount = pendingData.getDouble("payments." + key, 0);
            if (Double.isFinite(amount) && amount > 0) pending.put(id, amount);
        } catch (IllegalArgumentException ignored) { getLogger().warning("Skipped invalid pending payment " + key); }
    }
    private void savePending() {
        YamlConfiguration y = new YamlConfiguration();
        for (Map.Entry<UUID, Double> entry : pending.entrySet()) y.set("payments." + entry.getKey(), entry.getValue());
        try { y.save(pendingFile); pendingData = y; }
        catch (Exception ex) { getLogger().severe("Could not save pending.yml: " + ex.getMessage()); }
    }
    private void queuePayment(UUID player, double amount) {
        if (amount <= 0 || !Double.isFinite(amount)) return;
        pending.merge(player, amount, Double::sum);
        savePending();
    }
    private boolean saveListings() {
        YamlConfiguration y=new YamlConfiguration();
        for(Listing l:listings.values()){String b="listings."+l.id;y.set(b+".seller",l.seller.toString());y.set(b+".name",l.sellerName);y.set(b+".price",l.price);y.set(b+".item",l.item);}
        try{y.save(listingFile);listingData=y;return true;}catch(Exception ex){getLogger().severe("Could not save listings.yml: "+ex.getMessage());return false;}
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String cmd=command.getName().toLowerCase(Locale.ROOT);
        if(cmd.equals("corvuseconomy")){
            if(!sender.hasPermission("corvuseconomy.admin")){msg(sender,"&cNo permission.");return true;}
            if(args.length==1&&args[0].equalsIgnoreCase("reload")){reloadConfig();prefix=color(getConfig().getString("settings.prefix","&8[&2&lCORVUS&8] "));loadShop();msg(sender,"&aReloaded shop data: "+categories.size()+" categories.");return true;}
            msg(sender,"&7Use &e/ce reload&7.");return true;
        }
        if(!(sender instanceof Player p)){msg(sender,"&cPlayers only.");return true;}
        if(cmd.equals("shop")){if(categories.isEmpty()){msg(p,"&cThe shop has no loaded categories. Ask an admin to check the server console.");return true;}openCategories(p);return true;}
        if(args.length==0||args[0].equalsIgnoreCase("browse")){openAuction(p,0,0);return true;}
        if(args[0].equalsIgnoreCase("mine")){openAuction(p,1,0);return true;}
        if(args[0].equalsIgnoreCase("sell")){
            if(args.length!=2){msg(p,"&7Usage: &e/ah sell <price>");return true;}
            double price;try{price=Double.parseDouble(args[1]);}catch(Exception e){msg(p,"&cEnter a valid price.");return true;}
            if(!Double.isFinite(price)||price<=0){msg(p,"&cPrice must be greater than zero.");return true;}
            ItemStack hand=p.getInventory().getItemInMainHand();if(hand.getType().isAir()){msg(p,"&cHold the item you want to list.");return true;}
            int count=0;for(Listing l:listings.values())if(l.seller.equals(p.getUniqueId()))count++;
            if(count>=getConfig().getInt("settings.listings-per-player",10)){msg(p,"&cYou reached your active listing limit.");return true;}
            long id=nextId++;ItemStack item=hand.clone();p.getInventory().setItemInMainHand(null);
            listings.put(id,new Listing(id,p.getUniqueId(),p.getName(),item,price));
            if(!saveListings()){listings.remove(id);Map<Integer,ItemStack> overflow=p.getInventory().addItem(item);for(ItemStack drop:overflow.values())p.getWorld().dropItemNaturally(p.getLocation(),drop);msg(p,"&cCould not save listing; your item was returned.");return true;}
            msg(p,"&aListed &f"+item.getAmount()+"x "+pretty(item.getType())+" &afor &6"+format(price)+" &8(#"+id+")");return true;
        }
        if(args[0].equalsIgnoreCase("cancel")&&args.length==2){long id;try{id=Long.parseLong(args[1]);}catch(Exception e){msg(p,"&cInvalid listing ID.");return true;}Listing l=listings.get(id);if(l==null||!l.seller.equals(p.getUniqueId())){msg(p,"&cYou don't own that active listing.");return true;}if(!canFit(p,l.item)){msg(p,"&cMake room in your inventory first.");return true;}p.getInventory().addItem(l.item.clone());listings.remove(id);if(!saveListings()){listings.put(id,l);removeExact(p,l.item,l.item.getAmount());msg(p,"&cCould not save cancellation; item returned to listing.");return true;}msg(p,"&aListing #"+id+" cancelled; item returned.");return true;}
        msg(p,"&7Use &e/ah&7, &e/ah sell <price>&7, &e/ah mine&7, or &e/ah cancel <id>&7.");return true;
    }

    private void openCategories(Player p){MenuHolder h=new MenuHolder(MenuType.CATEGORIES,null,0);Inventory inv=Bukkit.createInventory(h,54,color("&0&lCORVUS  &8/  &2SHOP"));h.inventory=inv;fill(inv);int slot=10;for(Category c:categories.values()){if(slot==17||slot==26||slot==35||slot==44)slot+=2;ItemStack icon=new ItemStack(c.icon);meta(icon, categoryColor(c.name)+"&l"+c.title,"&7Browse category","&8Items: &f"+c.entries.size(),"","&eClick to explore");inv.setItem(slot,icon);h.categorySlots.put(slot,c.name);slot++;}inv.setItem(49,button(Material.EMERALD,"&a&lYOUR BALANCE","&7"+format(balance(p))));p.openInventory(inv);}
    private void openShop(Player p,String category,int page){Category c=categories.get(category);if(c==null){openCategories(p);return;}int size=getConfig().getInt("settings.shop-page-size",45);int pages=Math.max(1,(c.entries.size()+size-1)/size);page=Math.max(0,Math.min(page,pages-1));MenuHolder h=new MenuHolder(MenuType.SHOP,category,page);Inventory inv=Bukkit.createInventory(h,54,color("&0&lCORVUS  &8/  ")+c.title);h.inventory=inv;fill(inv);int start=page*size;for(int i=start;i<Math.min(start+size,c.entries.size());i++){ShopEntry e=c.entries.get(i);ItemStack it=new ItemStack(e.material,Math.max(1,Math.min(64,e.stack)));List<String> lore=new ArrayList<>();lore.add(color("&8━━━━━━━━━━━━━━━━"));if(e.buy>=0)lore.add(color("&aLeft-click: &fBuy 1 &8• &6"+format(e.buy)));if(e.sell>=0)lore.add(color("&cRight-click: &fSell 1 &8• &6"+format(e.sell)));lore.add(color("&7Shift-click: &f64 items"));lore.add(color("&8━━━━━━━━━━━━━━━━"));ItemMeta im=it.getItemMeta();if(im!=null){im.setLore(lore);it.setItemMeta(im);}inv.setItem(i-start,it);h.shopSlots.put(i-start,e);}inv.setItem(45,button(Material.ARROW,"&eBack","&7Categories"));inv.setItem(49,button(Material.GOLD_INGOT,"&6&lCORVUS SHOP","&7Balance: &f"+format(balance(p))));if(page>0)inv.setItem(48,button(Material.SPECTRAL_ARROW,"&ePrevious page"));if(page<pages-1)inv.setItem(50,button(Material.SPECTRAL_ARROW,"&eNext page"));inv.setItem(52,button(Material.PAPER,"&bPage "+(page+1)+" / "+pages));p.openInventory(inv);}
    private void openAuction(Player p,int mode,int page){List<Listing> visible=new ArrayList<>();for(Listing l:listings.values())if(mode==0||l.seller.equals(p.getUniqueId()))visible.add(l);int pages=Math.max(1,(visible.size()+44)/45);page=Math.max(0,Math.min(page,pages-1));MenuHolder h=new MenuHolder(mode==0?MenuType.AUCTION:MenuType.MINE,null,page);Inventory inv=Bukkit.createInventory(h,54,color("&0&lCORVUS  &8/  &6AUCTION HOUSE"));h.inventory=inv;fill(inv);int start=page*45;for(int i=start;i<Math.min(start+45,visible.size());i++){Listing l=visible.get(i);ItemStack it=l.item.clone();ItemMeta im=it.getItemMeta();if(im!=null){List<String> lore=im.hasLore()?new ArrayList<>(im.getLore()):new ArrayList<>();lore.add(color("&8━━━━━━━━━━━━━━━━"));lore.add(color("&7Seller: &f"+l.sellerName));lore.add(color("&7Price: &6"+format(l.price)));lore.add(color("&8Listing #"+l.id));lore.add(color(l.seller.equals(p.getUniqueId())?"&eClick to cancel":"&aClick to purchase"));im.setLore(lore);it.setItemMeta(im);}inv.setItem(i-start,it);h.listingSlots.put(i-start,l.id);}inv.setItem(45,button(Material.BOOK,"&eHow to sell","&7Hold an item and type &f/ah sell <price>"));if(page>0)inv.setItem(48,button(Material.SPECTRAL_ARROW,"&ePrevious page"));inv.setItem(49,button(Material.GOLD_INGOT,"&6&lYOUR BALANCE","&7"+format(balance(p))));if(page<pages-1)inv.setItem(50,button(Material.SPECTRAL_ARROW,"&eNext page"));inv.setItem(53,button(Material.CHEST,"&eMy listings","&7View your active listings"));inv.setItem(52,button(Material.PAPER,"&bPage "+(page+1)+" / "+pages));if(visible.isEmpty())inv.setItem(22,button(Material.BARRIER,"&cNo listings yet","&7Be the first to list an item"));p.openInventory(inv);}
    private void fill(Inventory inv){
        Material[] trim={Material.GREEN_STAINED_GLASS_PANE,Material.CYAN_STAINED_GLASS_PANE,Material.PURPLE_STAINED_GLASS_PANE,Material.YELLOW_STAINED_GLASS_PANE,Material.LIGHT_BLUE_STAINED_GLASS_PANE,Material.MAGENTA_STAINED_GLASS_PANE,Material.LIME_STAINED_GLASS_PANE,Material.ORANGE_STAINED_GLASS_PANE,Material.WHITE_STAINED_GLASS_PANE};
        for(int i=45;i<54;i++) inv.setItem(i,button(trim[i-45],"&8 "));
    }
    private String categoryColor(String name){
        String n=name.toLowerCase(Locale.ROOT);
        if(n.contains("ore")||n.contains("block"))return "&b";
        if(n.contains("pot")||n.contains("enchant"))return "&d";
        if(n.contains("farm")||n.contains("food"))return "&a";
        if(n.contains("mob")||n.contains("spawn"))return "&c";
        if(n.contains("redstone")||n.contains("work"))return "&e";
        return "&2";
    }
    private ItemStack button(Material m,String name,String... lore){ItemStack it=new ItemStack(m);meta(it,name,lore);return it;}
    private void meta(ItemStack it,String name,String... lore){ItemMeta im=it.getItemMeta();if(im!=null){im.setDisplayName(color(name));List<String> l=new ArrayList<>();for(String s:lore)l.add(color(s));im.setLore(l);it.setItemMeta(im);}}

    @EventHandler public void onDrag(InventoryDragEvent e){if(e.getView().getTopInventory().getHolder() instanceof MenuHolder)e.setCancelled(true);}
    @EventHandler public void onClick(InventoryClickEvent e){if(!(e.getWhoClicked() instanceof Player p)||!(e.getView().getTopInventory().getHolder() instanceof MenuHolder h))return;e.setCancelled(true);if(e.getClickedInventory()!=e.getView().getTopInventory())return;int slot=e.getSlot();if(slot<0)return;
        if(h.type==MenuType.CATEGORIES){String cat=h.categorySlots.get(slot);if(cat!=null)openShop(p,cat,0);return;}
        if(h.type==MenuType.SHOP){if(slot==45){openCategories(p);return;}if(slot==48&&h.page>0){openShop(p,h.category,h.page-1);return;}if(slot==50){openShop(p,h.category,h.page+1);return;}ShopEntry entry=h.shopSlots.get(slot);if(entry==null)return;boolean buy=e.isLeftClick();boolean sell=e.isRightClick();if(!buy&&!sell)return;int amount=e.isShiftClick()?64:1;amount=Math.min(amount,64);if(buy){if(entry.buy<0){msg(p,"&cThis item cannot be bought.");return;}purchaseShop(p,entry,amount);}else{if(entry.sell<0){msg(p,"&cThis item cannot be sold.");return;}sellShop(p,entry,amount);}openShop(p,h.category,h.page);return;}
        if(h.type==MenuType.AUCTION||h.type==MenuType.MINE){int mode=h.type==MenuType.MINE?1:0;if(slot==53){openAuction(p,1,0);return;}if(slot==48&&h.page>0){openAuction(p,mode,h.page-1);return;}if(slot==50){openAuction(p,mode,h.page+1);return;}if(slot>=45)return;Long id=h.listingSlots.get(slot);if(id==null)return;Listing l=listings.get(id);if(l==null){openAuction(p,mode,h.page);return;}if(l.seller.equals(p.getUniqueId())){if(!canFit(p,l.item)){msg(p,"&cMake room in your inventory before cancelling.");return;}p.getInventory().addItem(l.item.clone());listings.remove(id);if(!saveListings()){listings.put(id,l);removeExact(p,l.item,l.item.getAmount());msg(p,"&cSave failed; cancellation reverted.");return;}msg(p,"&aListing cancelled; item returned.");}else buyAuction(p,l);openAuction(p,mode,h.page);}
    }
    private boolean canFit(Player p, ItemStack item) {
        Inventory probe = Bukkit.createInventory(null, p.getInventory().getStorageContents().length);
        probe.setContents(p.getInventory().getStorageContents());
        return probe.addItem(item.clone()).isEmpty();
    }
    private void purchaseShop(Player p,ShopEntry e,int requested){
        int amount=Math.min(requested,64);
        while(amount>0&&(e.buy*amount>balance(p)||!canFit(p,new ItemStack(e.material,amount)))) amount--;
        if(amount==0){msg(p,"&cNot enough money or inventory space.");return;}
        double total=e.buy*amount;
        if(!withdraw(p,total)){msg(p,"&cPayment failed. No items were taken.");return;}
        p.getInventory().addItem(new ItemStack(e.material,amount));
        msg(p,"&aPurchased &f"+amount+"x "+pretty(e.material)+" &afor &6"+format(total));
    }
    private void sellShop(Player p,ShopEntry e,int requested){int have=0;for(ItemStack it:p.getInventory().getContents())if(it!=null&&it.getType()==e.material)have+=it.getAmount();int amount=Math.min(requested,have);if(amount<=0){msg(p,"&cYou don't have that item.");return;}double total=e.sell*amount;if(!removeItems(p,e.material,amount)){msg(p,"&cCould not remove items; sale cancelled.");return;}if(!deposit(p,total)){Map<Integer,ItemStack> overflow=p.getInventory().addItem(new ItemStack(e.material,amount));for(ItemStack drop:overflow.values())p.getWorld().dropItemNaturally(p.getLocation(),drop);msg(p,"&cPayment failed; items returned.");return;}msg(p,"&aSold &f"+amount+"x "+pretty(e.material)+" &afor &6"+format(total));}
    private boolean removeItems(Player p,Material m,int amount){int left=amount;for(int i=0;i<p.getInventory().getSize()&&left>0;i++){ItemStack it=p.getInventory().getItem(i);if(it!=null&&it.getType()==m){int take=Math.min(left,it.getAmount());it.setAmount(it.getAmount()-take);if(it.getAmount()<=0)p.getInventory().setItem(i,null);left-=take;}}return left==0;}
    private void buyAuction(Player buyer,Listing l){
        if(balance(buyer)<l.price){msg(buyer,"&cNot enough money.");return;}
        if(!canFit(buyer,l.item)){msg(buyer,"&cYour inventory is full.");return;}
        if(!withdraw(buyer,l.price)){msg(buyer,"&cPayment failed.");return;}
        listings.remove(l.id);
        if(!saveListings()){
            listings.put(l.id,l);
            if(!deposit(buyer,l.price)) queuePayment(buyer.getUniqueId(),l.price);
            msg(buyer,"&cCould not save sale; your payment has been refunded or queued.");return;
        }
        buyer.getInventory().addItem(l.item.clone());
        OfflinePlayer seller=Bukkit.getOfflinePlayer(l.seller);
        if(!deposit(seller,l.price)) queuePayment(l.seller,l.price);
        msg(buyer,"&aPurchased listing #"+l.id+" from &f"+l.sellerName+" &afor &6"+format(l.price));
        Player online=Bukkit.getPlayer(l.seller);if(online!=null)msg(online,"&aYour listing #"+l.id+" sold for &6"+format(l.price)+"&a.");
    }
    private void removeExact(Player p,ItemStack target,int count){int left=count;for(int i=0;i<p.getInventory().getSize()&&left>0;i++){ItemStack it=p.getInventory().getItem(i);if(it!=null&&it.isSimilar(target)){int take=Math.min(left,it.getAmount());it.setAmount(it.getAmount()-take);if(it.getAmount()<=0)p.getInventory().setItem(i,null);left-=take;}}}
    private void payPending(Player p){Double amount=pending.get(p.getUniqueId());if(amount!=null&&amount>0&&deposit(p,amount)){pending.remove(p.getUniqueId());savePending();}}
    @EventHandler public void onJoin(org.bukkit.event.player.PlayerJoinEvent e){payPending(e.getPlayer());}
    @Override public void onDisable(){if(listings!=null&&listingFile!=null)saveListings();if(pendingFile!=null)savePending();}
    private String pretty(Material m){String s=m.name().toLowerCase(Locale.ROOT).replace('_',' ');return Character.toUpperCase(s.charAt(0))+s.substring(1);}

    private enum MenuType{CATEGORIES,SHOP,AUCTION,MINE}
    private static final class MenuHolder implements InventoryHolder{final MenuType type;final String category;final int page;Inventory inventory;final Map<Integer,String> categorySlots=new HashMap<>();final Map<Integer,ShopEntry> shopSlots=new HashMap<>();final Map<Integer,Long> listingSlots=new HashMap<>();MenuHolder(MenuType t,String c,int p){type=t;category=c;page=p;}@Override public Inventory getInventory(){return inventory;}}
    private record ShopEntry(Material material,double buy,double sell,int stack){}
    private record Category(String name,String title,Material icon,List<ShopEntry> entries){}
    private record Listing(long id,UUID seller,String sellerName,ItemStack item,double price){}
}
